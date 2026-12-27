package dev.skillsgateway.server.storage;

import io.github.reqstool.annotations.Requirements;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.eclipse.jgit.errors.MissingObjectException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevSort;
import org.eclipse.jgit.revwalk.RevWalk;

/**
 * The commits the gateway serves in place of upstream ones (GW_FACADE_0045): the same tree, author,
 * committer and message, no upstream parent and no signature, a parent that the gateway served
 * before, and a {@code gateway-upstream} header naming the commit that was approved. So nothing that
 * was never approved is reachable from a served reference. {@code refs/snapshots/<upstream sha>}
 * keeps its name and points at the served commit.
 */
public final class ServedCommits {

    private static final String UPSTREAM_HEADER = "gateway-upstream ";

    private ServedCommits() {}

    /** The approved upstream commit behind {@code served}; its own name where it has no such header. */
    public static String upstreamOf(Repository repository, ObjectId served) throws IOException {
        if (!repository.getObjectDatabase().has(served)) {
            return served.name();
        }
        try (RevWalk walk = new RevWalk(repository)) {
            if (walk.parseAny(served) instanceof RevCommit commit) {
                walk.parseBody(commit);
                return header(commit.getRawBuffer()).orElse(served.name());
            }
            return served.name();
        }
    }

    private static Optional<String> header(byte[] raw) {
        for (String line : new String(raw, StandardCharsets.ISO_8859_1).split("\n", -1)) {
            if (line.isEmpty()) {
                break;
            }
            if (line.startsWith(UPSTREAM_HEADER)) {
                return Optional.of(line.substring(UPSTREAM_HEADER.length()));
            }
        }
        return Optional.empty();
    }

    /**
     * Writes the served form of {@code source}: only its tree, author, committer, encoding and
     * message bytes are taken over, so no parent, signature or other header of it survives.
     */
    public static ObjectId compose(Repository from, Repository into, ObjectId source, ObjectId parent, String upstream)
            throws IOException {
        byte[] raw;
        try (RevWalk walk = new RevWalk(from)) {
            RevCommit commit = walk.parseCommit(source);
            walk.parseBody(commit);
            raw = commit.getRawBuffer();
        }
        // One byte per character, so the message and identities are copied exactly.
        String text = new String(raw, StandardCharsets.ISO_8859_1);
        int end = text.indexOf("\n\n");
        String headers = end < 0 ? text : text.substring(0, end);
        StringBuilder composed = new StringBuilder();
        for (String line : headers.split("\n")) {
            if (line.startsWith("tree ")) {
                composed.append(line).append('\n');
                if (parent != null) {
                    composed.append("parent ").append(parent.name()).append('\n');
                }
            } else if (line.startsWith("author ") || line.startsWith("committer ") || line.startsWith("encoding ")) {
                composed.append(line).append('\n');
            }
        }
        composed.append(UPSTREAM_HEADER).append(upstream).append('\n');
        composed.append(end < 0 ? "\n" : text.substring(end + 1));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bytes.write(composed.toString().getBytes(StandardCharsets.ISO_8859_1));
        try (ObjectInserter inserter = into.newObjectInserter()) {
            ObjectId id = inserter.insert(Constants.OBJ_COMMIT, bytes.toByteArray());
            inserter.flush();
            return id;
        }
    }

    /**
     * What takes {@code revoked} out of the served history: every commit built on it is composed
     * again on the nearest one that stays. Answers the references to move, a null target meaning
     * delete, with the served tip first and {@code revoked}'s own reference last, so an interrupted
     * run can be repeated.
     */
    public static Map<String, ObjectId> without(Repository repository, String revoked) throws IOException {
        Map<String, Ref> refs = servedRefs(repository);
        Map<ObjectId, ObjectId> moved = new HashMap<>();
        Map<ObjectId, Boolean> dropped = new HashMap<>();
        List<ObjectId> order = new ArrayList<>();
        Map<ObjectId, ObjectId> parents = new HashMap<>();
        Map<ObjectId, String> upstreams = new HashMap<>();
        try (RevWalk walk = new RevWalk(repository)) {
            walk.sort(RevSort.TOPO);
            walk.sort(RevSort.REVERSE, true);
            for (Ref ref : refs.values()) {
                try {
                    walk.markStart(walk.parseCommit(ref.getObjectId()));
                } catch (MissingObjectException e) {
                    throw new IOException("%s points to an object that is not there".formatted(ref.getName()), e);
                }
            }
            for (RevCommit commit : walk) {
                ObjectId id = commit.copy();
                order.add(id);
                walk.parseBody(commit);
                upstreams.put(id, header(commit.getRawBuffer()).orElse(id.name()));
                if (commit.getParentCount() > 0) {
                    parents.put(id, commit.getParent(0).copy());
                }
            }
        }
        for (ObjectId commit : order) {
            ObjectId parent = parents.get(commit);
            ObjectId newParent = parent == null ? null : moved.get(parent);
            if (revoked.equals(upstreams.get(commit))) {
                dropped.put(commit, true);
                moved.put(commit, newParent);
            } else if (parent != null && !parent.equals(newParent)) {
                moved.put(commit, compose(repository, repository, commit, newParent, upstreams.get(commit)));
            } else {
                moved.put(commit, commit);
            }
        }
        Map<String, ObjectId> edits = new LinkedHashMap<>();
        String pinned = GitStorage.SNAPSHOT_REF_PREFIX + revoked;
        refs.values().stream()
                .sorted(Comparator.comparing((Ref ref) -> !GitStorage.SERVED_REF.equals(ref.getName())))
                .filter(ref -> !ref.getName().equals(pinned))
                .forEach(ref -> {
                    ObjectId old = ref.getObjectId();
                    if (dropped.containsKey(old)) {
                        edits.put(ref.getName(), null);
                    } else if (!old.equals(moved.get(old))) {
                        edits.put(ref.getName(), moved.get(old));
                    }
                });
        // Also where no reference of that name is left: it goes unconditionally.
        if (refs.containsKey(pinned) || repository.exactRef(pinned) != null) {
            edits.put(pinned, null);
        }
        // A tip that is the revoked commit with no reference to say so, as the catalog's is.
        Ref tip = refs.get(GitStorage.SERVED_REF);
        if (tip != null && tip.getObjectId().name().equals(revoked)) {
            edits.put(GitStorage.SERVED_REF, null);
        }
        return edits;
    }

    /**
     * Rewrites references published before GW_FACADE_0045, which name upstream commits themselves
     * and so carry their whole history. The result depends only on what is stored, so two instances
     * doing it compose the same commits.
     */
    public static Map<String, ObjectId> withoutUpstreamHistory(Repository repository) throws IOException {
        Map<String, Ref> refs = servedRefs(repository);
        Ref tip = refs.get(GitStorage.SERVED_REF);
        record Pin(String upstream, ObjectId id, int time) {}
        List<Pin> legacy = new ArrayList<>();
        try (RevWalk walk = new RevWalk(repository)) {
            for (Ref ref : refs.values()) {
                String name = ref.getName();
                if (name.startsWith(GitStorage.SNAPSHOT_REF_PREFIX)
                        && name.endsWith("/" + ref.getObjectId().name())) {
                    legacy.add(new Pin(
                            ref.getObjectId().name(),
                            ref.getObjectId(),
                            walk.parseCommit(ref.getObjectId()).getCommitTime()));
                }
            }
        }
        // Oldest first, and the served one last, so that it descends from the others.
        legacy.sort(Comparator.comparing((Pin pin) -> tip != null && pin.id().equals(tip.getObjectId()))
                .thenComparingInt(Pin::time)
                .thenComparing(Pin::upstream));
        Map<String, ObjectId> edits = new LinkedHashMap<>();
        ObjectId parent = null;
        for (Pin pin : legacy) {
            parent = compose(repository, repository, pin.id(), parent, pin.upstream());
            edits.put(GitStorage.SNAPSHOT_REF_PREFIX + pin.upstream(), parent);
            if (tip != null && pin.id().equals(tip.getObjectId())) {
                edits.put(GitStorage.SERVED_REF, parent);
            }
        }
        return edits;
    }

    private static Map<String, Ref> servedRefs(Repository repository) throws IOException {
        Map<String, Ref> refs = new LinkedHashMap<>();
        Ref tip = repository.exactRef(GitStorage.SERVED_REF);
        if (tip != null) {
            refs.put(tip.getName(), tip);
        }
        for (Ref ref : repository.getRefDatabase().getRefsByPrefix(GitStorage.SNAPSHOT_REF_PREFIX)) {
            refs.put(ref.getName(), ref);
        }
        return refs;
    }

    /** Tells the recorder about every snapshot reference that was moved to a served commit. */
    @Requirements({"GW_FACADE_0045"})
    public static void record(ServedCommitRecorder recorder, String marketplace, Map<String, ObjectId> edits) {
        edits.forEach((ref, id) -> {
            if (id != null && ref.startsWith(GitStorage.SNAPSHOT_REF_PREFIX)) {
                recorder.served(marketplace, ref.substring(GitStorage.SNAPSHOT_REF_PREFIX.length()), id.name());
            }
        });
    }
}
