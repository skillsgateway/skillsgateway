package dev.skillsgateway.server.vetting;

import dev.skillsgateway.server.ingestion.ManifestPolicy;
import dev.skillsgateway.server.ingestion.PluginComponents;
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
 * snapshot; the vetter turns them into findings that never affect the verdict.
 */
final class McpDegradation {

    /** Frontmatter fields an MCP client does not act on. */
    static final List<String> IGNORED_FIELDS = List.of("allowed-tools", "model", "agent", "context", "hooks");

    private static final String MANIFEST_PATH = ".claude-plugin/marketplace.json";
    private static final String PLUGIN_JSON = ".claude-plugin/plugin.json";

    private final SnapshotUnderVetting snapshot;
    private final Map<String, String> byRoot = new HashMap<>();
    private PluginComponents.Files files;
    private PluginComponents.Manifest manifest;
    private Map<String, List<String>> entries;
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

    /** The plugin root of a skill's SKILL.md: everything before its {@code skills/<name>/SKILL.md} tail. */
    static String rootOf(String skillPath) {
        String directory = skillPath.substring(0, skillPath.lastIndexOf('/'));
        String skills = directory.substring(0, directory.lastIndexOf('/'));
        return skills.equals("skills") ? "" : skills.substring(0, skills.length() - "/skills".length());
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
            hooks |= !components.hooks().isEmpty() || !components.hookModules().isEmpty();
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
                return snapshot.read(path);
            }
        };
        entries = new HashMap<>();
        if (all.contains(MANIFEST_PATH)) {
            byte[] content = snapshot.read(MANIFEST_PATH);
            try {
                manifest = content == null ? null : PluginComponents.Manifest.parse(MANIFEST_PATH, content);
            } catch (IOException | RuntimeException e) {
                manifest = null;
            }
            if (manifest != null) {
                entries.putAll(PluginComponents.entriesByRoot(manifest, ManifestPolicy.MAX_PLUGINS));
            }
        }
        for (String path : all) {
            if (path.equals(PLUGIN_JSON) || path.endsWith("/" + PLUGIN_JSON)) {
                entries.putIfAbsent(
                        path.substring(0, path.length() - PLUGIN_JSON.length()).replaceAll("/$", ""),
                        java.util.Collections.singletonList(null));
            }
        }
    }

    @Requirements({"GW_VETTING_0073"})
    static String message(String skill, List<String> fields, String shipped) {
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
