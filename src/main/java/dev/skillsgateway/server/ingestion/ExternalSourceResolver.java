package dev.skillsgateway.server.ingestion;

import dev.skillsgateway.server.config.SkillsGatewayProperties;
import dev.skillsgateway.server.storage.RefTransitions;
import io.github.reqstool.annotations.Requirements;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.TransportCommand;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.TransportHttp;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Fetches the external plugin sources a manifest declares and this gateway's configuration admits
 * (GW_INGEST_0023), into the quarantine repository of the marketplace being ingested.
 *
 * <p>Quarantine is the only place unapproved content may land, and it is never served, so the
 * fetched content is invisible to clients until {@link ManifestRewriter} has grafted it into a
 * composite commit and a reviewer has approved that commit. The references this holds the fetched
 * tips on are scaffolding: they are removed in a {@code finally}, so a failure leaves the fetched
 * objects unreachable rather than leaving a half-resolved state behind for the next pass to find.
 *
 * <p>Every fetch goes through {@link GuardedHttpConnectionFactory}, installed on that one transport
 * rather than on JGit's JVM-wide static, and every source is measured against
 * {@link ResolutionBudget} before it is accepted. Any refusal ends the whole resolution: a manifest
 * is resolved completely or not at all, which is what GW_INGEST_0027 turns into "the snapshot is rejected"
 * and GW_INGEST_0021 relies on.
 */
@Component
public class ExternalSourceResolver {

    /** Where fetched tips are held while the composite is built. Pruned before this returns. */
    static final String SCAFFOLD_PREFIX = "refs/plugin-sources/";

    private static final Logger log = LoggerFactory.getLogger(ExternalSourceResolver.class);

    private final SkillsGatewayProperties properties;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public ExternalSourceResolver(SkillsGatewayProperties properties) {
        this(properties, Clock.systemUTC());
    }

    /** The clock directly, so a test can cross the deadline rather than wait for it. */
    ExternalSourceResolver(SkillsGatewayProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * One source, fetched and pinned — with what the manifest declared and what the fetch
     * measured, because the closure (GW_INGEST_0030.1) records both and nothing downstream could
     * reconstruct them.
     */
    public record Resolved(
            String pluginName,
            String sourceType,
            String declaredSource,
            /* The subdirectory a git-subdir source names, or null: the tree is then the root. */
            String declaredPath,
            String cloneUrl,
            ObjectId sha,
            ObjectId tree,
            long objectCount,
            long inflatedBytes) {}

    /**
     * Either every source resolved, or the reason none of them count. There is deliberately no
     * partial outcome: a caller cannot accidentally proceed with some of a manifest resolved.
     */
    public record Resolution(List<Resolved> resolved, String violation) {

        static Resolution refused(String violation) {
            return new Resolution(List.of(), violation);
        }

        public boolean rejected() {
            return violation != null;
        }
    }

    @Requirements({
        "GW_INGEST_0023",
        "GW_INGEST_0025",
        "GW_INGEST_0026",
        "GW_INGEST_0077",
        "GW_INGEST_0077.2",
        "GW_INGEST_0077.3"
    })
    public Resolution resolve(Repository quarantine, List<ManifestPolicy.Admitted> admitted) {
        if (admitted.isEmpty()) {
            return new Resolution(List.of(), null);
        }
        SkillsGatewayProperties.ExternalSources config = properties.ingestion().externalSources();
        ResolutionBudget budget = new ResolutionBudget(config.budgets(), clock);
        SourceUrlPolicy urlPolicy = new SourceUrlPolicy(
                Set.copyOf(properties.allowedUrlSchemes().stream()
                        .map(scheme -> scheme.toLowerCase(Locale.ROOT))
                        .toList()),
                budget.maxRedirects());
        SourceAddressPolicy addressPolicy = new SourceAddressPolicy(config.allowPrivateNetworks());

        // Identical clone URLs are fetched once. That is also the visited set a later increment
        // needs if the closure ever goes deeper than one level.
        Map<String, Fetched> byUrl = new LinkedHashMap<>();
        // What one fetch contributes is decided per (clone URL, path): two github plugins on one URL
        // are one contribution, measured once, while two git-subdir paths into one repository are
        // two subtrees, each measured and each counted towards the closure.
        Map<List<String>, Resolved> bySource = new LinkedHashMap<>();
        List<Resolved> resolved = new ArrayList<>();
        try {
            for (ManifestPolicy.Admitted source : admitted) {
                String expired = budget.expired();
                if (expired != null) {
                    return Resolution.refused(expired);
                }
                String path = source.source() instanceof PluginSource.GitSubdir subdir ? subdir.path() : null;
                List<String> key = java.util.Arrays.asList(source.cloneUrl(), path);
                Resolved already = bySource.get(key);
                if (already != null) {
                    resolved.add(new Resolved(
                            source.pluginName(),
                            source.source().typeName(),
                            declared(source.source()),
                            already.declaredPath(),
                            already.cloneUrl(),
                            already.sha(),
                            already.tree(),
                            already.objectCount(),
                            already.inflatedBytes()));
                    continue;
                }
                Fetched fetched = byUrl.get(source.cloneUrl());
                if (fetched == null) {
                    fetched = fetch(quarantine, source, urlPolicy, addressPolicy, budget, byUrl.size());
                    if (fetched.violation() != null) {
                        return Resolution.refused(fetched.violation());
                    }
                    byUrl.put(source.cloneUrl(), fetched);
                }
                Selected selected = select(quarantine, source, fetched, path);
                if (selected.violation() != null) {
                    return Resolution.refused(selected.violation());
                }
                String overBudget = budget.accept(source.pluginName(), selected.measurement());
                if (overBudget != null) {
                    return Resolution.refused(overBudget);
                }
                Resolved result = new Resolved(
                        source.pluginName(),
                        source.source().typeName(),
                        declared(source.source()),
                        path,
                        source.cloneUrl(),
                        fetched.sha(),
                        selected.tree(),
                        selected.measurement().objects(),
                        selected.measurement().inflatedBytes());
                bySource.put(key, result);
                resolved.add(result);
            }
            return new Resolution(List.copyOf(resolved), null);
        } finally {
            pruneScaffolding(quarantine);
        }
    }

    /** One fetched commit, with what the transfer cost: the received bytes belong to the fetch. */
    private record Fetched(ObjectId sha, ObjectId root, long receivedBytes, String violation) {

        static Fetched refused(String violation) {
            return new Fetched(null, null, 0, violation);
        }
    }

    /** The tree one source contributes out of a fetched commit, measured. */
    private record Selected(ObjectId tree, ResolutionBudget.Measurement measurement, String violation) {

        static Selected refused(String violation) {
            return new Selected(null, null, violation);
        }
    }

    private Fetched fetch(
            Repository quarantine,
            ManifestPolicy.Admitted source,
            SourceUrlPolicy urlPolicy,
            SourceAddressPolicy addressPolicy,
            ResolutionBudget budget,
            int slot) {
        String cloneUrl = source.cloneUrl();
        String targetRefusal = urlPolicy.refuseTarget(cloneUrl);
        if (targetRefusal != null) {
            return Fetched.refused(refusal(source, targetRefusal));
        }
        String scaffoldRef = SCAFFOLD_PREFIX + slot;
        int timeoutSeconds = (int) Math.max(1, remaining(budget).toSeconds());
        GuardedHttpConnectionFactory guard = new GuardedHttpConnectionFactory(
                urlPolicy,
                addressPolicy,
                cloneUrl,
                budget.maxReceivedBytes(),
                timeoutSeconds * 1000,
                timeoutSeconds * 1000);
        guard.stopWhen(budget::expired);
        try (Git git = new Git(quarantine)) {
            harden(
                            git.fetch()
                                    .setRemote(cloneUrl)
                                    .setRefSpecs(new RefSpec("+" + Constants.HEAD + ":" + scaffoldRef))
                                    .setCheckFetchedObjects(true),
                            guard,
                            timeoutSeconds)
                    .call();
        } catch (GitAPIException | RuntimeException e) {
            if (guard.violation() != null) {
                return Fetched.refused(refusal(source, guard.violation()));
            }
            log.debug("external source fetch failed for {}: {}", cloneUrl, e.toString());
            return Fetched.refused(refusal(source, "the source could not be fetched (" + rootMessage(e) + ")"));
        }
        try {
            ObjectId sha = quarantine.resolve(scaffoldRef);
            if (sha == null) {
                return Fetched.refused(refusal(source, "the source produced no commit"));
            }
            try (RevWalk walk = new RevWalk(quarantine)) {
                RevCommit commit = walk.parseCommit(sha);
                return new Fetched(sha, commit.getTree().getId(), guard.receivedBytes(), null);
            }
        } catch (IOException e) {
            return Fetched.refused(refusal(source, "the fetched content could not be read (" + rootMessage(e) + ")"));
        }
    }

    /**
     * The tree this source grafts, and what it costs. The root for every source but git-subdir; for
     * git-subdir the tree at its path, reached one segment at a time so that every step can be
     * checked (GW_INGEST_0077.3). {@code TreeWalk.forPath} over the whole path would answer the
     * final entry without saying what the walk passed through.
     */
    private Selected select(Repository quarantine, ManifestPolicy.Admitted source, Fetched fetched, String path) {
        try {
            ObjectId tree = fetched.root();
            if (path != null) {
                String[] segments = path.split("/");
                for (int i = 0; i < segments.length; i++) {
                    String prefix = String.join("/", java.util.Arrays.copyOfRange(segments, 0, i + 1));
                    try (TreeWalk step = TreeWalk.forPath(quarantine, segments[i], tree)) {
                        if (step == null) {
                            return Selected.refused(refusal(
                                    source,
                                    "path '%s' does not exist at %s"
                                            .formatted(path, fetched.sha().name())));
                        }
                        FileMode mode = step.getFileMode(0);
                        if (mode == FileMode.SYMLINK) {
                            return Selected.refused(refusal(
                                    source,
                                    "path '%s' is reached through a symbolic link at '%s'".formatted(path, prefix)));
                        }
                        if (mode == FileMode.GITLINK) {
                            return Selected.refused(refusal(
                                    source,
                                    "path '%s' is reached through a submodule at '%s'".formatted(path, prefix)));
                        }
                        if (mode != FileMode.TREE) {
                            return Selected.refused(refusal(
                                    source,
                                    i == segments.length - 1
                                            ? "path '%s' is a file, not a directory".formatted(path)
                                            : "path '%s' passes through a file at '%s'".formatted(path, prefix)));
                        }
                        tree = step.getObjectId(0);
                    }
                }
            }
            return new Selected(tree, measure(quarantine, tree, fetched.receivedBytes()), null);
        } catch (IOException e) {
            return Selected.refused(refusal(source, "the fetched content could not be read (" + rootMessage(e) + ")"));
        }
    }

    /**
     * Puts the gateway's own policy on this one transport. Never
     * {@code HttpTransport.setConnectionFactory}: that is a JVM-wide static, and a fetch elsewhere
     * in the process silently inheriting an ingestion policy is the kind of coupling nobody finds
     * until it refuses something unrelated.
     */
    private static <C extends TransportCommand<C, T>, T> C harden(
            C command, GuardedHttpConnectionFactory guard, int timeoutSeconds) {
        command.setTimeout(timeoutSeconds);
        command.setTransportConfigCallback(transport -> {
            if (transport instanceof TransportHttp http) {
                http.setHttpConnectionFactory(guard);
            }
        });
        return command;
    }

    /**
     * What the grafted tree costs, walked once. This measures the tree that will be grafted — the
     * commit's root, or a git-subdir source's subtree — rather than the whole fetched history: it
     * is the content vetting, the inventory and the diff will all walk, and the received-byte
     * budget is what bounds the transfer itself (GW_INGEST_0077.2).
     */
    private static ResolutionBudget.Measurement measure(Repository repository, ObjectId tree, long receivedBytes)
            throws IOException {
        long objects = 0;
        long inflated = 0;
        long largestBlob = 0;
        int depth = 0;
        try (ObjectReader reader = repository.newObjectReader();
                TreeWalk walk = new TreeWalk(repository, reader)) {
            walk.addTree(tree);
            walk.setRecursive(false);
            while (walk.next()) {
                objects++;
                depth = Math.max(depth, walk.getDepth() + 1);
                // Past these no budget admits the source, and a few objects can name any number of paths.
                if (objects > BoundedTree.MAX_ENTRIES || depth > BoundedTree.MAX_DEPTH) {
                    break;
                }
                if (walk.isSubtree()) {
                    walk.enterSubtree();
                    continue;
                }
                long size = reader.getObjectSize(walk.getObjectId(0), Constants.OBJ_BLOB);
                inflated += size;
                largestBlob = Math.max(largestBlob, size);
            }
        }
        return new ResolutionBudget.Measurement(receivedBytes, inflated, objects, largestBlob, depth);
    }

    private Duration remaining(ResolutionBudget budget) {
        Duration left = budget.timeLeft();
        return left.isZero() ? Duration.ofSeconds(1) : left;
    }

    /**
     * The scaffolding goes whether the resolution succeeded or not. On success the content is
     * reachable from the composite commit; on failure it becomes unreachable, which is what
     * "no partial graft" means in a repository where objects are written before they are named.
     */
    private static void pruneScaffolding(Repository quarantine) {
        try {
            Set<String> refs = new HashSet<>();
            for (Ref ref : quarantine.getRefDatabase().getRefsByPrefix(SCAFFOLD_PREFIX)) {
                refs.add(ref.getName());
            }
            for (String ref : refs) {
                RefTransitions.delete(quarantine, ref);
            }
        } catch (IOException e) {
            // Worth knowing about and not worth failing an ingestion over: a reference left here
            // serves nothing (quarantine is never served) and is overwritten by the next pass.
            log.warn("could not prune external source scaffolding refs: {}", e.toString());
        }
    }

    /** The source as the manifest wrote it, for the closure to keep beside what it became. */
    private static String declared(PluginSource source) {
        return switch (source) {
            case PluginSource.GitHub github -> github.ownerRepo();
            case PluginSource.GitUrl url -> url.url();
            // The path is its own field (GW_INGEST_0077.4), so the declared source stays the URL.
            case PluginSource.GitSubdir subdir -> subdir.url();
            default -> source.toString();
        };
    }

    private static String refusal(ManifestPolicy.Admitted source, String reason) {
        return "plugin '%s' declares an external source (%s) that could not be resolved: %s"
                .formatted(source.pluginName(), source.cloneUrl(), reason);
    }

    /**
     * The failure, reduced to text safe to record as a snapshot violation.
     *
     * <p>Sanitised, not merely trimmed. A transport failure's message can contain bytes the remote
     * sent — JGit quotes the response it could not parse — so an unsanitised message carries
     * attacker-controlled content into a violation column, a portal page and the audit ledger. A
     * NUL in it is not even storable: PostgreSQL refuses the insert, which turns a rejected snapshot
     * into a failed ingestion. Found by the flood case in
     * {@code ExternalSourceResolutionTests}, which is exactly the shape that produces one.
     */
    private static String rootMessage(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        if (message == null || message.isBlank()) {
            return cause.getClass().getSimpleName();
        }
        StringBuilder safe = new StringBuilder();
        for (int i = 0; i < message.length() && safe.length() < 200; i++) {
            char character = message.charAt(i);
            safe.append(character < 0x20 || character == 0x7F ? ' ' : character);
        }
        return safe.toString().trim();
    }
}
