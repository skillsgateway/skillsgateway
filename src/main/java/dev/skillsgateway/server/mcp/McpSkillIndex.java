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

    /** One file of a skill: where it is in the commit, and what a client verifies it against. */
    public record SkillFile(String repositoryPath, ObjectId blob, long size, String digest) {}

    /**
     * One served skill. {@code path} is its URI path on a marketplace endpoint, {@code files} its files
     * keyed by their path relative to the skill directory. Its frontmatter's {@code name} and
     * {@code description} are strings: a skill without them is withheld.
     */
    public record Skill(String path, Map<String, Object> frontmatter, SortedMap<String, SkillFile> files) {

        public String name() {
            return (String) frontmatter.get("name");
        }

        public String description() {
            return (String) frontmatter.get("description");
        }

        /** The path of {@code child} within the directory {@code relative} ({@code ""} for the root). */
        public static String child(String relative, String child) {
            return relative.isEmpty() ? child : relative + "/" + child;
        }

        /** Whether {@code relative} is the skill root ({@code ""}) or one of its subdirectories. */
        public boolean isDirectory(String relative) {
            if (relative.isEmpty()) {
                return true;
            }
            String prefix = relative + "/";
            SortedMap<String, SkillFile> under = files.tailMap(prefix);
            return !under.isEmpty() && under.firstKey().startsWith(prefix);
        }

        /** The direct children of a directory: each name, and whether it is a directory. */
        public Map<String, Boolean> children(String relative) {
            String prefix = relative.isEmpty() ? "" : relative + "/";
            Map<String, Boolean> children = new TreeMap<>();
            for (String file : files.tailMap(prefix).keySet()) {
                if (!file.startsWith(prefix)) {
                    break;
                }
                String rest = file.substring(prefix.length());
                int slash = rest.indexOf('/');
                children.merge(slash < 0 ? rest : rest.substring(0, slash), slash >= 0, Boolean::logicalOr);
            }
            return children;
        }
    }

    /** A skill and the path within it that a URI named. */
    public record Located(Skill skill, String relative) {

        /** Whether the URI named the skill's own {@code SKILL.md}. */
        public boolean isSkillMd() {
            return relative.equals(SkillLayout.SKILL_MD);
        }

        /** The file the URI named, if it names one. */
        public Optional<SkillFile> file() {
            return Optional.ofNullable(skill.files().get(relative));
        }

        public boolean isDirectory() {
            return skill.isDirectory(relative);
        }
    }

    /** A skill not served, by its directory name, and the reason. */
    public record Withheld(String skill, String reason) {}

    private final Map<String, Skill> skills;
    private final List<Withheld> withheld;

    private McpSkillIndex(Map<String, Skill> skills, List<Withheld> withheld) {
        this.skills = Collections.unmodifiableMap(skills);
        this.withheld = List.copyOf(withheld);
    }

    /** Every served skill, ordered by path. */
    public Collection<Skill> skills() {
        return skills.values();
    }

    public List<Withheld> withheld() {
        return withheld;
    }

    /**
     * The skill whose path the segments start with, and the rest as a relative path. Skill paths are
     * kept prefix-free when the index is built, so at most one skill matches.
     */
    public Optional<Located> locate(List<String> segments) {
        for (int length = segments.size(); length >= 1; length--) {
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
            Map<String, Skill> accepted = new TreeMap<>();
            List<Withheld> withheld = new ArrayList<>();
            for (SkillLayout.Skill candidate : discovered.skills()) {
                SortedMap<String, BoundedTree.Entry> own = discovered.filesOf(candidate);
                McpSkillPolicy.Verdict verdict = McpSkillPolicy.check(reader, candidate, own, accepted.keySet());
                if (verdict.withheld() != null) {
                    withheld.add(new Withheld(candidate.name(), verdict.withheld()));
                    continue;
                }
                int prefix = candidate.directory().length() + 1;
                SortedMap<String, SkillFile> files = new TreeMap<>();
                for (Map.Entry<String, BoundedTree.Entry> file : own.entrySet()) {
                    files.put(
                            file.getKey().substring(prefix),
                            file(reader, file.getKey(), file.getValue().id()));
                }
                String path = candidate.servedPath();
                accepted.put(
                        path,
                        new Skill(
                                path,
                                McpFrontmatterJson.of(verdict.frontmatter()),
                                Collections.unmodifiableSortedMap(files)));
            }
            return new McpSkillIndex(accepted, withheld);
        }
    }

    /** A file of the commit: its size from the object, and its SHA-256 from a stream of it. */
    @Requirements({"GW_FACADE_0037"})
    private static SkillFile file(ObjectReader reader, String repositoryPath, ObjectId blob) throws IOException {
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
        return new SkillFile(
                repositoryPath,
                blob,
                loader.getSize(),
                "sha256:" + HexFormat.of().formatHex(sha256.digest()));
    }
}
