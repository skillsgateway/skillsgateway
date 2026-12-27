package dev.skillsgateway.server.ingestion;

import io.github.reqstool.annotations.Requirements;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import tools.jackson.databind.JsonNode;

/**
 * Where a tree's skills are and what each is called: the one reading shared by the MCP index, which
 * serves them, and by the vetters that report on them, so the two cannot disagree about what a skill is
 * (GW_FACADE_0037, GW_INGEST_0028, GW_VETTING_0073).
 */
public final class SkillLayout {

    public static final String SKILL_MD = "SKILL.md";

    private static final String SKILL_MD_TAIL = "/" + SKILL_MD;
    private static final String SKILLS_DIRECTORY = "skills";

    private SkillLayout() {}

    /**
     * One skill: the plugin name it is served under ({@code null} for a skill directory no named plugin
     * claims), the root of the plugin it ships in, and its {@code SKILL.md}.
     */
    public record Skill(String plugin, String root, String skillMd) {

        /** A skill directory no named plugin claims, found by its {@link #isSkillDefinition} shape alone. */
        public static Skill plain(String skillMd) {
            return new Skill(null, rootOf(skillMd), skillMd);
        }

        public String directory() {
            return directoryOf(skillMd);
        }

        /** The directory's name, which the specification requires the frontmatter {@code name} to equal. */
        public String name() {
            return nameOf(skillMd);
        }

        /**
         * {@code <plugin>/<name>}, or {@code <name>} for a plain skill: the name qualified by what ships
         * it, which is how every reader of the layout tells two same-named skills apart.
         */
        public String qualifiedPath() {
            return plugin == null ? name() : plugin + "/" + name();
        }
    }

    /**
     * {@code <...>/skills/<name>/SKILL.md}, the specification's own layout. Shape, not manifest: a skill
     * directory no manifest declares is still content the snapshot ships.
     */
    public static boolean isSkillDefinition(String path) {
        if (!path.endsWith(SKILL_MD_TAIL)) {
            return false;
        }
        String directory = directoryOf(path);
        int slash = directory.lastIndexOf('/');
        if (slash < 0) {
            return false;
        }
        String parent = directory.substring(0, slash);
        return parent.equals(SKILLS_DIRECTORY) || parent.endsWith('/' + SKILLS_DIRECTORY);
    }

    /** The directory of a {@code SKILL.md} path. */
    public static String directoryOf(String skillMd) {
        return skillMd.substring(0, skillMd.length() - SKILL_MD_TAIL.length());
    }

    /** The name of the directory of a {@code SKILL.md} path. */
    public static String nameOf(String skillMd) {
        String directory = directoryOf(skillMd);
        return directory.substring(directory.lastIndexOf('/') + 1);
    }

    /** The plugin root of a {@link #isSkillDefinition} path: what precedes its {@code skills/<name>/SKILL.md}. */
    public static String rootOf(String skillMd) {
        String directory = directoryOf(skillMd);
        String skills = directory.substring(0, directory.lastIndexOf('/'));
        return skills.equals(SKILLS_DIRECTORY)
                ? ""
                : skills.substring(0, skills.length() - SKILLS_DIRECTORY.length() - 1);
    }

    /**
     * The tree's marketplace manifest, or {@code null} when it is absent, over
     * {@link PluginComponents#MAX_DECLARATION_BYTES} (as {@code tree} reports it) or not JSON.
     *
     * @throws IOException when the tree cannot be read, which is not the same as no manifest
     */
    public static PluginComponents.Manifest manifest(PluginComponents.Files tree) throws IOException {
        byte[] content = tree.read(PluginComponents.MANIFEST_PATH);
        if (content == null) {
            return null;
        }
        try {
            return PluginComponents.Manifest.parse(PluginComponents.MANIFEST_PATH, content);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Every skill of a tree: each named plugin's skills in manifest order, including
     * the directories its {@code plugin.json} or entry declares, then every {@link #isSkillDefinition}
     * path no plugin claimed. A skill inside another's directory is supporting content of the enclosing
     * one and is left out. Only the first {@link ManifestPolicy#MAX_PLUGINS} entries are read.
     */
    @Requirements({"GW_FACADE_0037"})
    public static List<Skill> skills(PluginComponents.Files tree, PluginComponents.Manifest manifest) {
        List<Skill> skills = new ArrayList<>();
        Set<String> claimed = new HashSet<>();
        if (manifest != null) {
            PluginComponents.Cache cache = new PluginComponents.Cache();
            Set<String> listed = new HashSet<>();
            JsonNode entries = manifest.root().path("plugins");
            int readable = Math.min(entries.size(), ManifestPolicy.MAX_PLUGINS);
            for (int i = 0; i < readable; i++) {
                JsonNode plugin = entries.get(i);
                String name =
                        plugin.path("name").isString() ? plugin.get("name").asString() : null;
                String root = plugin.path("source").isString()
                        ? PluginComponents.normalizeRoot(plugin.get("source").asString())
                        : null;
                if (name == null || root == null) {
                    continue;
                }
                if (Thread.currentThread().isInterrupted()) {
                    throw new IllegalStateException("interrupted while listing skills");
                }
                // An entry that declares no skills lists what any other such entry of its root does,
                // and those are all claimed already.
                if (plugin.path("skills").isMissingNode() && !listed.add(root)) {
                    continue;
                }
                for (String skillMd :
                        PluginComponents.skillFiles(tree, root, manifest, PluginComponents.entryPointer(i), cache)) {
                    if (claimed.add(skillMd)) {
                        skills.add(new Skill(name, root, skillMd));
                    }
                }
            }
        }
        for (String path : new TreeSet<>(tree.paths())) {
            if (isSkillDefinition(path) && claimed.add(path)) {
                skills.add(Skill.plain(path));
            }
        }
        Set<String> directories = new HashSet<>();
        skills.forEach(skill -> directories.add(skill.directory()));
        return skills.stream()
                .filter(skill -> !nested(skill.directory(), directories))
                .toList();
    }

    private static boolean nested(String directory, Set<String> directories) {
        for (int slash = directory.lastIndexOf('/'); slash > 0; slash = directory.lastIndexOf('/', slash - 1)) {
            if (directories.contains(directory.substring(0, slash))) {
                return true;
            }
        }
        return false;
    }
}
