package dev.skillsgateway.server.vetting;

import dev.skillsgateway.server.ingestion.ManifestPolicy;
import dev.skillsgateway.server.ingestion.PluginComponents;
import dev.skillsgateway.server.ingestion.SkillLayout;
import io.github.reqstool.annotations.Requirements;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What a skill relies on that does not arrive over MCP (GW_VETTING_0073): frontmatter fields MCP clients
 * ignore, and the hooks or MCP servers of the plugin it ships in. Facts about content, read once per
 * snapshot; the vetter turns them into findings that never affect the verdict. Which skills MCP serves,
 * and under what name, is {@link SkillLayout}'s answer, the one the MCP index uses.
 */
final class McpDegradation {

    /** Frontmatter fields an MCP client does not act on. */
    static final List<String> IGNORED_FIELDS = List.of("allowed-tools", "model", "agent", "context", "hooks");

    private static final String PLUGIN_JSON = ".claude-plugin/plugin.json";

    private final SnapshotUnderVetting snapshot;
    private final Map<String, String> byRoot = new HashMap<>();
    private PluginComponents.Files files;
    private PluginComponents.Manifest manifest;
    private Map<String, List<String>> entries;
    private List<SkillLayout.Skill> served;
    private final PluginComponents.Cache cache = new PluginComponents.Cache();

    McpDegradation(SnapshotUnderVetting snapshot) {
        this.snapshot = snapshot;
    }

    /** The frontmatter fields of {@code fields} that MCP clients ignore, in a stable order. */
    static List<String> ignoredFields(Map<String, Object> fields) {
        if (fields == null) {
            return List.of();
        }
        return IGNORED_FIELDS.stream().filter(fields::containsKey).toList();
    }

    /** The skills MCP would serve from this snapshot, each with the name MCP serves it under. */
    List<SkillLayout.Skill> served() throws IOException {
        load();
        return served;
    }

    /** What the plugin at {@code root} ships beyond its skills, e.g. {@code "hooks and MCP servers"}, or null. */
    String shipped(String root) throws IOException {
        if (byRoot.containsKey(root)) {
            return byRoot.get(root);
        }
        load();
        boolean hooks = false;
        boolean servers = false;
        for (String entry : entries.getOrDefault(root, java.util.Collections.singletonList(null))) {
            PluginComponents.Components components =
                    PluginComponents.read(files, root, entry == null ? null : manifest, entry, cache);
            // A skill's or agent's frontmatter hooks run only while it is active: the skill's own are
            // its ignored "hooks" field, and neither degrades the plugin's other skills.
            hooks |= components.hooks().stream().anyMatch(hook -> "plugin".equals(hook.declaredBy()))
                    || !components.hookModules().isEmpty();
            servers |= !components.mcpServers().isEmpty();
        }
        String shipped = hooks && servers ? "hooks and MCP servers" : hooks ? "hooks" : servers ? "MCP servers" : null;
        byRoot.put(root, shipped);
        return shipped;
    }

    private void load() throws IOException {
        if (files != null) {
            return;
        }
        List<String> paths = new ArrayList<>();
        snapshot.walk(
                path -> {
                    paths.add(path);
                    return false;
                },
                (path, content) -> {});
        Set<String> all = new LinkedHashSet<>(paths);
        files = new PluginComponents.Files() {
            @Override
            public Collection<String> paths() {
                return all;
            }

            @Override
            public byte[] read(String path) throws IOException {
                // Capped as the MCP index caps declarations, so both read the same manifest or neither.
                byte[] content = snapshot.read(path);
                return content == null || content.length > PluginComponents.MAX_DECLARATION_BYTES ? null : content;
            }
        };
        entries = new HashMap<>();
        manifest = all.contains(PluginComponents.MANIFEST_PATH) ? SkillLayout.manifest(files) : null;
        if (manifest != null) {
            entries.putAll(PluginComponents.entriesByRoot(manifest, ManifestPolicy.MAX_PLUGINS));
        }
        for (String path : all) {
            if (path.equals(PLUGIN_JSON) || path.endsWith("/" + PLUGIN_JSON)) {
                entries.putIfAbsent(
                        path.substring(0, path.length() - PLUGIN_JSON.length()).replaceAll("/$", ""),
                        java.util.Collections.singletonList(null));
            }
        }
        served = SkillLayout.skills(files, manifest);
    }

    @Requirements({"GW_VETTING_0073"})
    static String message(String skill, List<String> fields, String shipped) {
        // Repeated for every skill, so a long plugin name is never repeated whole.
        skill = skill.length() > 200 ? skill.substring(0, 200) + "…" : skill;
        List<String> parts = new ArrayList<>();
        if (!fields.isEmpty()) {
            parts.add("its frontmatter sets " + String.join(", ", fields) + ", which MCP clients ignore");
        }
        if (shipped != null) {
            parts.add("its plugin ships " + shipped + ", which are not delivered over MCP");
        }
        return "skill " + skill + " will arrive degraded over MCP: " + String.join("; ", parts);
    }
}
