package dev.skillsgateway.server.mcp;

import dev.skillsgateway.server.ingestion.BoundedTree;
import dev.skillsgateway.server.ingestion.ManifestPolicy;
import dev.skillsgateway.server.ingestion.PluginComponents;
import dev.skillsgateway.server.policy.SkillFrontmatter;
import io.github.reqstool.annotations.Requirements;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import tools.jackson.databind.JsonNode;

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

    /** The extension's per-skill limits. */
    static final int MAX_FILES = 512;

    static final long MAX_BYTES = 16L * 1024 * 1024;

    static final String TOO_MANY_FILES = "too-many-files";
    static final String TOO_LARGE = "too-large";
    static final String NAME_MISMATCH = "name-mismatch";
    static final String INVALID_FRONTMATTER = "invalid-frontmatter";
    static final String URI_COLLISION = "uri-collision";

    static final String SKILL_MD = "SKILL.md";

    private static final String MANIFEST = ".claude-plugin/marketplace.json";

    /** The Agent Skills naming rule the extension requires of a skill's name. */
    private static final Pattern SKILL_NAME = Pattern.compile("^(?!.*--)[a-z0-9]([a-z0-9-]{0,62}[a-z0-9])?$");

    /** A plugin name usable as a URI segment, the first of which is the URI's authority. */
    private static final Pattern PREFIX = Pattern.compile("^[A-Za-z0-9]([A-Za-z0-9._-]{0,62}[A-Za-z0-9])?$");

    /** One file of a skill: where it is in the commit, and what a client verifies it against. */
    public record SkillFile(String repositoryPath, ObjectId blob, long size, String digest) {}

    /**
     * One served skill. {@code path} is its URI path on a marketplace endpoint, {@code files} its files
     * keyed by their path relative to the skill directory.
     */
    public record Skill(String path, Map<String, Object> frontmatter, SortedMap<String, SkillFile> files) {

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
    public record Located(Skill skill, String relative) {}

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

    /** A skill directory found in the commit, and the URI prefix it is served under ({@code null} for none). */
    private record Candidate(String prefix, String skillMd) {

        String directory() {
            return skillMd.substring(0, skillMd.length() - SKILL_MD.length() - 1);
        }

        String directoryName() {
            String directory = directory();
            return directory.substring(directory.lastIndexOf('/') + 1);
        }
    }

    /** Builds the index of {@code sha}. The commit must be in {@code repository}. */
    @Requirements({"GW_FACADE_0037", "GW_FACADE_0041"})
    static McpSkillIndex build(Repository repository, String sha) throws IOException {
        NavigableMap<String, BoundedTree.Entry> files = new TreeMap<>();
        try (RevWalk walk = new RevWalk(repository)) {
            RevCommit commit = walk.parseCommit(ObjectId.fromString(sha));
            for (BoundedTree.Entry entry : BoundedTree.files(repository, commit.getTree())) {
                // A symbolic link or a submodule is not file content a client can verify.
                if (entry.mode() == FileMode.REGULAR_FILE || entry.mode() == FileMode.EXECUTABLE_FILE) {
                    files.put(entry.path(), entry);
                }
            }
        }
        try (ObjectReader reader = repository.newObjectReader()) {
            return index(reader, files, candidates(reader, files));
        }
    }

    /**
     * Plugin skills in manifest order, including the directories a {@code plugin.json} declares, then
     * every {@code skills/<name>/SKILL.md} no plugin claimed. A skill inside another skill's directory
     * is supporting content of the enclosing one and is not served separately.
     */
    private static List<Candidate> candidates(ObjectReader reader, NavigableMap<String, BoundedTree.Entry> files)
            throws IOException {
        List<Candidate> candidates = new ArrayList<>();
        Set<String> claimed = new HashSet<>();
        BoundedTree.Entry manifestEntry = files.get(MANIFEST);
        if (manifestEntry != null) {
            PluginComponents.Manifest manifest = null;
            try {
                manifest = PluginComponents.Manifest.parse(MANIFEST, bytes(reader, manifestEntry.id()));
            } catch (IOException e) {
                // A manifest the gateway cannot read declares no plugin skills; plain skills still serve.
            }
            if (manifest != null) {
                PluginComponents.Files tree = new TreeFiles(reader, files);
                PluginComponents.Cache cache = new PluginComponents.Cache();
                JsonNode entries = manifest.root().path("plugins");
                int readable = Math.min(entries.size(), ManifestPolicy.MAX_PLUGINS);
                for (int i = 0; i < readable; i++) {
                    JsonNode plugin = entries.get(i);
                    String name =
                            plugin.path("name").isString() ? plugin.get("name").asString() : null;
                    String root = plugin.path("source").isString()
                            ? PluginComponents.normalizeRoot(
                                    plugin.get("source").asString())
                            : null;
                    if (name == null || root == null) {
                        continue;
                    }
                    for (String skillMd : PluginComponents.read(tree, root, manifest, "/plugins/" + i, cache)
                            .skillFiles()) {
                        if (claimed.add(skillMd)) {
                            candidates.add(new Candidate(name, skillMd));
                        }
                    }
                }
            }
        }
        for (String path : files.keySet()) {
            if (plainSkill(path) && claimed.add(path)) {
                candidates.add(new Candidate(null, path));
            }
        }
        Set<String> directories = new HashSet<>();
        candidates.forEach(candidate -> directories.add(candidate.directory()));
        return candidates.stream()
                .filter(candidate -> !nested(candidate.directory(), directories))
                .toList();
    }

    /** {@code <...>/skills/<name>/SKILL.md}, the shape skill-conformance vets. */
    private static boolean plainSkill(String path) {
        if (!path.endsWith("/" + SKILL_MD)) {
            return false;
        }
        String directory = path.substring(0, path.length() - SKILL_MD.length() - 1);
        int slash = directory.lastIndexOf('/');
        if (slash < 0) {
            return false;
        }
        String parent = directory.substring(0, slash);
        return parent.equals("skills") || parent.endsWith("/skills");
    }

    private static boolean nested(String directory, Set<String> directories) {
        for (int slash = directory.lastIndexOf('/'); slash > 0; slash = directory.lastIndexOf('/', slash - 1)) {
            if (directories.contains(directory.substring(0, slash))) {
                return true;
            }
        }
        return false;
    }

    private static McpSkillIndex index(
            ObjectReader reader, NavigableMap<String, BoundedTree.Entry> files, List<Candidate> candidates)
            throws IOException {
        Map<String, Skill> accepted = new TreeMap<>();
        List<Withheld> withheld = new ArrayList<>();
        for (Candidate candidate : candidates) {
            String prefix = candidate.directory() + "/";
            SortedMap<String, BoundedTree.Entry> own =
                    files.subMap(prefix, prefix.substring(0, prefix.length() - 1) + '0');
            String reason = withheldFor(reader, candidate, own, accepted.keySet());
            if (reason != null) {
                withheld.add(new Withheld(candidate.directoryName(), reason));
                continue;
            }
            byte[] skillMd = bytes(reader, own.get(candidate.skillMd()).id());
            SkillFrontmatter.Parsed parsed = SkillFrontmatter.parse(new String(skillMd, StandardCharsets.UTF_8));
            SortedMap<String, SkillFile> skillFiles = new TreeMap<>();
            for (Map.Entry<String, BoundedTree.Entry> file : own.entrySet()) {
                byte[] content = bytes(reader, file.getValue().id());
                skillFiles.put(
                        file.getKey().substring(prefix.length()),
                        new SkillFile(file.getKey(), file.getValue().id(), content.length, digest(content)));
            }
            String path = path(candidate);
            accepted.put(
                    path, new Skill(path, jsonSafe(parsed.fields()), Collections.unmodifiableSortedMap(skillFiles)));
        }
        return new McpSkillIndex(new LinkedHashMap<>(accepted), withheld);
    }

    private static String path(Candidate candidate) {
        return candidate.prefix() == null
                ? candidate.directoryName()
                : candidate.prefix() + "/" + candidate.directoryName();
    }

    /**
     * Why a skill is not served, or {@code null}. The limits come first, so a skill over them is reported
     * for the limit whatever else is wrong with it.
     */
    @Requirements({"GW_FACADE_0041"})
    private static String withheldFor(
            ObjectReader reader,
            Candidate candidate,
            SortedMap<String, BoundedTree.Entry> own,
            Set<String> acceptedPaths)
            throws IOException {
        if (own.size() > MAX_FILES) {
            return TOO_MANY_FILES;
        }
        long total = 0;
        for (BoundedTree.Entry file : own.values()) {
            total += reader.getObjectSize(file.id(), Constants.OBJ_BLOB);
            if (total > MAX_BYTES) {
                return TOO_LARGE;
            }
        }
        SkillFrontmatter.Parsed parsed = SkillFrontmatter.parse(
                new String(bytes(reader, own.get(candidate.skillMd()).id()), StandardCharsets.UTF_8));
        if (parsed.malformed()
                || parsed.absent()
                || !(parsed.fields().get("name") instanceof String name)
                || !(parsed.fields().get("description") instanceof String)) {
            return INVALID_FRONTMATTER;
        }
        if (!name.equals(candidate.directoryName())
                || !SKILL_NAME.matcher(name).matches()
                || (candidate.prefix() != null
                        && !PREFIX.matcher(candidate.prefix()).matches())) {
            return NAME_MISMATCH;
        }
        // A path equal to, or a directory of, one already served would make a URI name two files.
        String path = path(candidate);
        for (String other : acceptedPaths) {
            if (other.equals(path) || other.startsWith(path + "/") || path.startsWith(other + "/")) {
                return URI_COLLISION;
            }
        }
        return null;
    }

    private static byte[] bytes(ObjectReader reader, ObjectId blob) throws IOException {
        return reader.open(blob, Constants.OBJ_BLOB).getCachedBytes(Integer.MAX_VALUE);
    }

    static String digest(byte[] content) {
        try {
            return "sha256:"
                    + HexFormat.of()
                            .formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is a required JDK algorithm", e);
        }
    }

    /**
     * The frontmatter as YAML gave it, with the few values JSON has no type for written as a host's YAML
     * parser writes them: a timestamp as ISO-8601, binary as base64, a set as a list.
     */
    private static Map<String, Object> jsonSafe(Map<String, Object> fields) {
        Map<String, Object> safe = new LinkedHashMap<>();
        fields.forEach((key, value) -> safe.put(key, jsonValue(value)));
        return Collections.unmodifiableMap(safe);
    }

    private static Object jsonValue(Object value) {
        return switch (value) {
            case null -> null;
            case Map<?, ?> map -> {
                Map<String, Object> converted = new LinkedHashMap<>();
                map.forEach((key, item) -> converted.put(String.valueOf(key), jsonValue(item)));
                yield Collections.unmodifiableMap(converted);
            }
            case Collection<?> items ->
                items.stream().map(McpSkillIndex::jsonValue).toList();
            case Date date -> date.toInstant().atOffset(ZoneOffset.UTC).toString();
            case byte[] binary -> Base64.getEncoder().encodeToString(binary);
            default -> value;
        };
    }

    /** {@link PluginComponents.Files} over the indexed tree. */
    private record TreeFiles(ObjectReader reader, NavigableMap<String, BoundedTree.Entry> files)
            implements PluginComponents.Files {

        /** Declarations are small; a larger file is reported unread, as the ingest-time reader does. */
        private static final long MAX_DECLARATION_BYTES = 1024 * 1024;

        @Override
        public Collection<String> paths() {
            return files.keySet();
        }

        @Override
        public byte[] read(String path) throws IOException {
            BoundedTree.Entry entry = files.get(path);
            if (entry == null || reader.getObjectSize(entry.id(), Constants.OBJ_BLOB) > MAX_DECLARATION_BYTES) {
                return null;
            }
            return bytes(reader, entry.id());
        }
    }
}
