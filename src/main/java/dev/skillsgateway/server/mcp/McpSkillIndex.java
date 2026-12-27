package dev.skillsgateway.server.mcp;

import dev.skillsgateway.server.ingestion.BoundedTree;
import dev.skillsgateway.server.ingestion.SkillLayout;
import io.github.reqstool.annotations.Requirements;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Repository;

/**
 * The skills one served commit offers over MCP (GW_FACADE_0037, GW_FACADE_0041), with every file's size
 * and digest computed from that commit. Immutable, so one is built per {@code (marketplace, SHA)} and
 * shared.
 *
 * <p>A URI is resolved by looking its path up among the files this index holds, never by walking the
 * tree, so only a file the index put there can be read.
 */
@Requirements({"GW_FACADE_0037", "GW_FACADE_0041"})
public final class McpSkillIndex {

    private static final int DIGEST_BUFFER = 64 * 1024;

    /** One file of a skill: its blob in the commit, and what a client verifies it against. */
    public record SkillFile(ObjectId blob, long size, String digest) {}

    /**
     * One served skill. {@code path} is its URI path on a marketplace endpoint. Its frontmatter's
     * {@code name} and {@code description} are strings: a skill without them is withheld.
     */
    public record Skill(String path, Map<String, Object> frontmatter, McpSkillFiles files) {

        public String name() {
            return (String) frontmatter.get("name");
        }

        public String description() {
            return (String) frontmatter.get("description");
        }
    }

    /** A skill and the path within it that a URI named. */
    public record Located(Skill skill, String relative) {}

    /** What one commit's index may hold: each costs a read and a digest of every distinct file. */
    static final int MAX_SKILLS = 1000;

    static final long MAX_DIGESTED_BYTES = 256L * 1024 * 1024;

    private final Map<String, Skill> skills;
    private final List<McpWithheldSkill> withheld;
    /** The most segments any skill's path has: no longer prefix of a URI can name a skill. */
    private final int deepest;

    private McpSkillIndex(Map<String, Skill> skills, List<McpWithheldSkill> withheld) {
        this.skills = Collections.unmodifiableMap(skills);
        this.withheld = List.copyOf(withheld);
        this.deepest = skills.keySet().stream()
                .mapToInt(path -> path.split("/", -1).length)
                .max()
                .orElse(0);
    }

    /** Every served skill, ordered by path. */
    public Collection<Skill> skills() {
        return skills.values();
    }

    public List<McpWithheldSkill> withheld() {
        return withheld;
    }

    /**
     * The skill whose path the segments start with, and the rest as a relative path. Skill paths are
     * kept prefix-free when the index is built, so at most one skill matches. Only prefixes as deep as
     * the deepest skill path are tried, so a URI of many segments costs no more than a short one.
     */
    public Optional<Located> locate(List<String> segments) {
        for (int length = Math.min(segments.size(), deepest); length >= 1; length--) {
            Skill skill = skills.get(String.join("/", segments.subList(0, length)));
            if (skill != null) {
                return Optional.of(new Located(skill, String.join("/", segments.subList(length, segments.size()))));
            }
        }
        return Optional.empty();
    }

    /**
     * Builds the index of {@code sha}, which must be in {@code repository}: discovers its skills, withholds
     * those MCP cannot carry as written, and digests the files of the rest.
     */
    @Requirements({"GW_FACADE_0037", "GW_FACADE_0041"})
    static McpSkillIndex build(Repository repository, String sha) throws IOException {
        try (ObjectReader reader = repository.newObjectReader()) {
            McpSkillDiscovery.Discovered discovered = McpSkillDiscovery.discover(repository, reader, sha);
            TreeMap<String, Skill> accepted = new TreeMap<>();
            List<McpWithheldSkill> withheld = new ArrayList<>();
            // Skills that share a blob share its digest, so a tree of repeats is read once.
            Map<ObjectId, SkillFile> digested = new HashMap<>();
            long digestedBytes = 0;
            for (SkillLayout.Skill candidate : discovered.skills()) {
                SortedMap<String, BoundedTree.Entry> own = discovered.filesOf(candidate);
                switch (McpSkillPolicy.check(reader, candidate, own, accepted.navigableKeySet())) {
                    case McpSkillPolicy.Withheld(String reason) ->
                        withheld.add(new McpWithheldSkill(candidate.name(), reason));
                    case McpSkillPolicy.Accepted(Map<String, Object> frontmatter) -> {
                        long added = 0;
                        for (ObjectId blob : own.values().stream()
                                .map(BoundedTree.Entry::id)
                                .distinct()
                                .toList()) {
                            if (!digested.containsKey(blob)) {
                                added += reader.getObjectSize(blob, Constants.OBJ_BLOB);
                            }
                        }
                        if (accepted.size() >= MAX_SKILLS || digestedBytes + added > MAX_DIGESTED_BYTES) {
                            withheld.add(new McpWithheldSkill(candidate.name(), McpWithheldSkill.INDEX_LIMIT));
                            continue;
                        }
                        digestedBytes += added;
                        int prefix = candidate.directory().length() + 1;
                        SortedMap<String, SkillFile> files = new TreeMap<>();
                        for (Map.Entry<String, BoundedTree.Entry> file : own.entrySet()) {
                            ObjectId blob = file.getValue().id();
                            SkillFile known = digested.get(blob);
                            if (known == null) {
                                known = file(reader, blob);
                                digested.put(blob, known);
                            }
                            files.put(file.getKey().substring(prefix), known);
                        }
                        String path = candidate.qualifiedPath();
                        accepted.put(path, new Skill(path, frontmatter, new McpSkillFiles(files)));
                    }
                }
            }
            return new McpSkillIndex(accepted, withheld);
        }
    }

    /** A file of the commit: its size from the object, and its SHA-256 from a stream of it. */
    @Requirements({"GW_FACADE_0037"})
    private static SkillFile file(ObjectReader reader, ObjectId blob) throws IOException {
        ObjectLoader loader = reader.open(blob, Constants.OBJ_BLOB);
        MessageDigest sha256;
        try {
            sha256 = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is a required JDK algorithm", e);
        }
        try (InputStream content = loader.openStream()) {
            byte[] buffer = new byte[DIGEST_BUFFER];
            for (int read = content.read(buffer); read >= 0; read = content.read(buffer)) {
                sha256.update(buffer, 0, read);
            }
        }
        return new SkillFile(blob, loader.getSize(), "sha256:" + HexFormat.of().formatHex(sha256.digest()));
    }
}
