package dev.skillsgateway.server.ingestion;

import dev.skillsgateway.server.config.Json;
import dev.skillsgateway.server.policy.SkillFrontmatter;
import io.github.reqstool.annotations.Requirements;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.IntFunction;
import java.util.stream.StreamSupport;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The one reading of the Claude Code plugin layout (GW_INGEST_0045): which commands, agents, hooks,
 * MCP servers and LSP servers a plugin root provides, from their default locations and from what the plugin's
 * {@code .claude-plugin/plugin.json} and its marketplace entry declare. Shared by the inventory
 * and the {@code executable-surface} vetter so the two cannot disagree about what a plugin's hooks
 * are.
 *
 * <p>Pure over a {@link Files} view, and it never throws on content: a declaration it cannot read
 * leaves that component out, and an unreadable hook declaration is returned as a
 * {@link Problem} for the vetter to report — the inventory also feeds the policy gate's facts, so
 * one malformed file must not cost the whole inventory.
 */
public final class PluginComponents {

    /** Where a marketplace repository declares its plugins. */
    public static final String MANIFEST_PATH = ".claude-plugin/marketplace.json";

    /** Declarations are small; a {@link Files} reports a larger one unread rather than inflating it. */
    public static final long MAX_DECLARATION_BYTES = 1024 * 1024;

    private static final ObjectMapper MAPPER = Json.MAPPER;
    private static final String PLUGIN_JSON = ".claude-plugin/plugin.json";

    private PluginComponents() {}

    /** The files of one pinned tree: every path, and a file's bytes. */
    public interface Files {

        Collection<String> paths();

        /** The file's bytes, or {@code null} when it is over the scan size limit or absent. */
        byte[] read(String path) throws IOException;
    }

    /**
     * What has been read of one tree, shared by the reads of its plugins (GW_INGEST_0074). A
     * manifest may name the same source root under up to {@link ManifestPolicy#MAX_PLUGINS} entries,
     * and every entry reads every skill's frontmatter under that root: without the cache the cost is
     * entries times skills, though the tree holds each file once. A file's frontmatter hooks depend
     * only on the file and on what declares it, so each pair is parsed once. Not thread-safe: one per
     * tree, per caller.
     */
    public static final class Cache {

        private final Map<String, Frontmatter> frontmatter = new HashMap<>();
        private final Map<String, JsonFile> json = new HashMap<>();
        private final Map<String, HookModule> modules = new HashMap<>();
        private final Set<String> measuredModules = new java.util.HashSet<>();
        private NavigableSet<String> paths;
        private Map<String, String> lowered;
        private final Map<Set<String>, List<String>> skills = new HashMap<>();
        private long components;
        private long characters;
        private long moduleBytes;

        /** Counts what a read is about to keep, against what one tree may hold (GW_INGEST_0078). */
        private void charge(long records, long size) {
            components += records;
            characters += size;
            if (components > MAX_COMPONENTS || characters > MAX_COMPONENT_CHARACTERS) {
                throw new TooMany("the snapshot's plugins provide more than %d components or %d characters of them"
                        .formatted(MAX_COMPONENTS, MAX_COMPONENT_CHARACTERS));
            }
        }
    }

    /** More components than any marketplace ships, counted over every plugin of one tree. */
    static final int MAX_COMPONENTS = 100_000;

    private static final long MAX_COMPONENT_CHARACTERS = 16L * 1024 * 1024;

    /** What one tree's hook modules and their imports may add up to, each module counting its own. */
    private static final long MAX_MODULE_BYTES = 64L * 1024 * 1024;

    /** A tree past one of the component bounds. */
    public static final class TooMany extends RuntimeException {
        TooMany(String message) {
            super(message);
        }
    }

    /** One file's frontmatter hooks, or the problem that kept them from being read. */
    private record Frontmatter(List<Hook> hooks, Problem problem) {}

    /** One JSON declaration file, or the problem that kept it from being read; both null when absent. */
    private record JsonFile(Manifest parsed, Problem problem) {}

    /** The keys a marketplace entry can declare components under: every key {@link #read} reads from an entry. */
    static final List<String> ENTRY_COMPONENT_KEYS =
            List.of("commands", "agents", "hooks", "mcpServers", "lspServers", "skills");

    /**
     * The manifest's plugins as each root and the JSON pointers of the entries to read it with
     * (GW_VETTING_0047). Claude Code installs every entry as a plugin, so every entry that declares
     * components of its own is read, not only the first over its root. Entries that declare none all
     * read the same thing, the root's defaults, so the first of them stands for the rest; it is still
     * read when a declaring entry came first, because a declaration can replace a default scan for
     * its own entry only. Only the first {@code limit} entries are read.
     */
    @Requirements({"GW_VETTING_0047"})
    public static Map<String, List<String>> entriesByRoot(Manifest manifest, int limit) {
        Map<String, List<String>> roots = new LinkedHashMap<>();
        if (manifest == null) {
            return roots;
        }
        Set<String> plainRead = new java.util.HashSet<>();
        JsonNode entries = manifest.root().path("plugins");
        int read = Math.min(entries.size(), limit);
        for (int i = 0; i < read; i++) {
            JsonNode entry = entries.get(i);
            JsonNode source = entry.path("source");
            String root = source.isString() ? normalizeRoot(source.asString("")) : null;
            if (root == null) {
                continue;
            }
            boolean declares = ENTRY_COMPONENT_KEYS.stream().anyMatch(entry::has);
            if (declares || plainRead.add(root)) {
                roots.computeIfAbsent(root, key -> new ArrayList<>()).add(entryPointer(i));
            }
        }
        return roots;
    }

    @Schema(name = "PluginComponent", description = "A command, agent, MCP server or LSP server a plugin provides")
    public record Component(
            @Schema(description = "Name: the file name without .md, the command map key, or the MCP or LSP server key")
            String name,

            @Schema(description = "Where it is defined: its file, or path:line of an inline declaration")
            String path) {}

    @Schema(
            name = "PluginHook",
            description = "A hook a plugin declares: something Claude Code runs without the user invoking it")
    public record Hook(
            @Schema(description = "The event that triggers it, e.g. SessionStart, PostToolUse, Stop")
            String event,

            @Schema(description = "The tool-name matcher that narrows the trigger, or null for every occurrence")
            String matcher,

            @Schema(
                    description = "Handler type",
                    allowableValues = {"command", "http", "mcp_tool", "prompt", "agent"})
            String type,

            @Schema(description = "What it runs: the command with its arguments, the URL, the MCP tool or the prompt")
            String runs,

            @Schema(description = "path:line of the declaration")
            String location,

            @Schema(
                    description = "plugin for a plugin hook; 'skill <name>' or 'agent <name>' for one declared"
                            + " in that skill's or agent's frontmatter, which runs while it is active")
            String declaredBy) {}

    @Schema(name = "PluginHookProblem", description = "Something a hook declares that could not be read")
    public record Problem(
            @Schema(description = "The file, or path:line of the declaration or import")
            String path,

            @Schema(description = "What could not be read, and why")
            String message) {}

    @Schema(name = "PluginSite", description = "A name a hook module uses, and where")
    public record Site(
            @Schema(description = "The event name, or the engine interface after $.")
            String name,

            @Schema(description = "path:line of its first appearance")
            String location) {}

    @Schema(
            name = "PluginHookModule",
            description = "A hook module (GW_INGEST_0065): code Claude Code loads in-process for every session")
    public record HookModule(
            @Schema(description = "The module's file") String path,

            @Schema(description = "path:line of the declaration that names it")
            String location,

            @Schema(description = "Events it registers with on(...) calls a source scan can see")
            List<Site> events,

            @Schema(description = "Engine interfaces it reaches as $.<name>")
            List<Site> uses,

            @Schema(description = "The module and every plugin file it imports, in the order followed")
            List<String> files,

            @Schema(description = "Files it loads that could not be read, so no rule read them")
            List<Problem> unscanned) {}

    /**
     * A local (stdio) MCP server: what Claude Code runs to start it, located at its {@code command}
     * value. A server reached over a URL runs nothing locally and has none.
     */
    public record McpCommand(String name, String location, String command, List<String> args) {}

    /** LSP servers by name, in load order: a name declared later replaces an earlier one in place. */
    private record Lsp(Map<String, Component> servers, Map<String, McpCommand> commands) {}

    /** Everything one plugin root provides beside its skills. */
    public record Components(
            List<Component> commands,
            List<Component> agents,
            List<Hook> hooks,
            List<HookModule> hookModules,
            List<Component> mcpServers,
            List<McpCommand> mcpCommands,
            List<Component> lspServers,
            List<McpCommand> lspCommands,
            List<String> skillFiles,
            List<Problem> hookProblems,
            List<McpCommand> bundles) {}

    /**
     * A parsed JSON file with the line every value starts on, keyed by JSON pointer — what locates
     * an inline declaration at {@code path:line}.
     */
    public record Manifest(String path, JsonNode root, Map<String, Integer> lines) {

        private static final int MAX_LOCATED_VALUES = 200_000;
        private static final long MAX_POINTER_CHARACTERS = 16L * 1024 * 1024;

        public static Manifest parse(String path, byte[] content) throws IOException {
            Map<String, Integer> lines = new HashMap<>();
            long characters = 0;
            try (JsonParser parser = MAPPER.createParser(content)) {
                JsonToken token;
                while ((token = parser.nextToken()) != null) {
                    if (token == JsonToken.PROPERTY_NAME || token.isStructEnd()) {
                        continue;
                    }
                    String pointer = parser.streamReadContext().pathAsPointer().toString();
                    characters += pointer.length();
                    // Each value's pointer repeats every key above it (GW_INGEST_0078).
                    if (lines.size() >= MAX_LOCATED_VALUES || characters > MAX_POINTER_CHARACTERS) {
                        throw new IOException("too many values, or keys too long, to locate each one");
                    }
                    lines.putIfAbsent(pointer, parser.currentTokenLocation().getLineNr());
                }
            } catch (JacksonException e) {
                throw new IOException(e.getMessage(), e);
            }
            JsonNode root = Json.io(() -> MAPPER.readTree(content));
            if (root == null) {
                throw new IOException("empty document");
            }
            return new Manifest(path, root, Map.copyOf(lines));
        }

        /** {@code path:line} of the value at {@code pointer}, or the bare path when it has none. */
        String locate(String pointer) {
            Integer line = lines.get(pointer);
            return line == null ? path : path + ":" + line;
        }
    }

    /** The JSON pointer of the manifest's {@code index}th plugin entry, e.g. {@code /plugins/0}. */
    public static String entryPointer(int index) {
        return "/plugins/" + index;
    }

    /**
     * A manifest {@code source} as a root relative to the repository: {@code ""} for the top level,
     * {@code null} for one that is absolute or escapes the repository.
     */
    public static String normalizeRoot(String source) {
        if (source == null) {
            return null;
        }
        return resolve("", source);
    }

    /**
     * The components of the plugin at {@code root}.
     *
     * @param manifest the marketplace manifest, or {@code null} when the plugin has no entry in it
     * @param entryPointer JSON pointer of the plugin's entry in {@code manifest}, e.g. {@code /plugins/0}
     */
    @Requirements({"GW_INGEST_0045"})
    /** Only the skill files {@link #read} would list, without building any other component. */
    static List<String> skillFiles(Files files, String root, Manifest manifest, String entryPointer, Cache cache) {
        Reader reader = new Reader(files, root, cache);
        Manifest plugin = reader.json(join(root, PLUGIN_JSON), "hooks");
        JsonNode entry = manifest == null || entryPointer == null
                ? null
                : manifest.root().at(entryPointer);
        return List.copyOf(reader.skillFiles(plugin, entry == null || entry.isMissingNode() ? null : entry));
    }

    public static Components read(Files files, String root, Manifest manifest, String entryPointer) {
        return read(files, root, manifest, entryPointer, new Cache());
    }

    /**
     * {@link #read(Files, String, Manifest, String)} with a {@link Cache} shared by every plugin of the same
     * tree, for a caller that reads many plugins of one tree (GW_INGEST_0074).
     */
    @Requirements({"GW_INGEST_0045", "GW_INGEST_0074", "GW_INGEST_0078", "GW_VETTING_0084"})
    public static Components read(Files files, String root, Manifest manifest, String entryPointer, Cache cache) {
        Reader reader = new Reader(files, root, cache);
        Manifest plugin = reader.json(join(root, PLUGIN_JSON), "hooks");
        JsonNode entry = manifest == null || entryPointer == null
                ? null
                : manifest.root().at(entryPointer);
        if (entry != null && entry.isMissingNode()) {
            entry = null;
        }

        List<Component> commands = new ArrayList<>();
        List<Component> agents = new ArrayList<>();
        List<Hook> hooks = new ArrayList<>();
        List<Component> mcp = new ArrayList<>();
        List<McpCommand> mcpCommands = new ArrayList<>();

        declared(reader, plugin, entry, manifest, entryPointer, "commands", "commands", commands);
        declared(reader, plugin, entry, manifest, entryPointer, "agents", "agents", agents);

        Manifest defaultHooks = reader.json(join(root, "hooks/hooks.json"), "hooks");
        if (defaultHooks != null) {
            reader.hooks(defaultHooks.root(), defaultHooks, "", join(root, "hooks"), hooks);
        }
        if (plugin != null) {
            reader.hookDeclaration(plugin.root().path("hooks"), plugin, "/hooks", hooks);
        }
        if (entry != null) {
            reader.hookDeclaration(entry.path("hooks"), manifest, entryPointer + "/hooks", hooks);
        }

        Manifest defaultMcp = reader.json(join(root, ".mcp.json"), "MCP servers");
        if (defaultMcp != null) {
            reader.mcpFile(defaultMcp, mcp, mcpCommands);
        }
        if (plugin != null) {
            reader.mcpDeclaration(plugin.root().path("mcpServers"), plugin, "/mcpServers", mcp, mcpCommands);
        }
        if (entry != null) {
            reader.mcpDeclaration(entry.path("mcpServers"), manifest, entryPointer + "/mcpServers", mcp, mcpCommands);
        }

        Lsp lsp = new Lsp(new LinkedHashMap<>(), new LinkedHashMap<>());
        Manifest defaultLsp = reader.json(join(root, ".lsp.json"), "LSP servers");
        if (defaultLsp != null) {
            reader.lspServers(defaultLsp.root(), defaultLsp, "", lsp);
        }
        if (plugin != null) {
            reader.lspDeclaration(plugin.root().path("lspServers"), plugin, "/lspServers", lsp);
        }
        if (entry != null) {
            reader.lspDeclaration(entry.path("lspServers"), manifest, entryPointer + "/lspServers", lsp);
        }

        reader.statusLine(hooks);
        reader.unreadable(plugin, entry);
        List<String> skillFiles = reader.skillFiles(plugin, entry);
        for (String skill : skillFiles) {
            reader.frontmatterHooks(skill, "skill " + parentName(skill), hooks);
        }
        for (Component agent : agents) {
            // An inline declaration is located at path:line, which is no file of the tree.
            if (reader.exists(agent.path())) {
                reader.frontmatterHooks(agent.path(), "agent " + agent.name(), hooks);
            }
        }
        for (Component command : commands) {
            if (reader.exists(command.path())) {
                reader.frontmatterHooks(command.path(), "command " + command.name(), hooks);
            }
        }
        return new Components(
                List.copyOf(commands),
                List.copyOf(agents),
                List.copyOf(hooks),
                List.copyOf(reader.modules.values()),
                List.copyOf(mcp),
                List.copyOf(mcpCommands),
                List.copyOf(lsp.servers().values()),
                List.copyOf(lsp.commands().values()),
                List.copyOf(skillFiles),
                List.copyOf(reader.problems),
                List.copyOf(reader.bundles));
    }

    /** The command bodies a {@code plugin.json} or the marketplace manifest holds inline, by where. */
    @Requirements({"GW_VETTING_0085"})
    public static Map<String, String> inlineCommands(Manifest manifest) {
        Map<String, String> bodies = new LinkedHashMap<>();
        inlineCommands(manifest, manifest.root().path("commands"), "/commands", bodies);
        JsonNode plugins = manifest.root().path("plugins");
        for (int index = 0; index < plugins.size(); index++) {
            inlineCommands(manifest, plugins.get(index).path("commands"), "/plugins/" + index + "/commands", bodies);
        }
        return bodies;
    }

    private static void inlineCommands(Manifest doc, JsonNode commands, String pointer, Map<String, String> bodies) {
        if (commands.isObject()) {
            commands.properties().forEach(field -> {
                JsonNode content = field.getValue().path("content");
                if (content.isString()) {
                    bodies.put(doc.locate(pointer + "/" + escape(field.getKey())), content.asString(""));
                }
            });
        }
    }

    /** Whether a path is a file {@link #inlineCommands} can find bodies in. */
    public static boolean mayHoldCommands(String path) {
        return path.equals(".claude-plugin/marketplace.json") || path.endsWith(PLUGIN_JSON);
    }

    /**
     * Commands or agents: the manifest's paths when it declares the key — which replaces the
     * default scan — else every {@code .md} under the default directory. A marketplace entry's
     * paths are appended to a plugin.json, and stand in for one when there is none.
     */
    private static void declared(
            Reader reader,
            Manifest plugin,
            JsonNode entry,
            Manifest manifest,
            String entryPointer,
            String key,
            String defaultDirectory,
            List<Component> out) {
        boolean pluginDeclares = plugin != null && plugin.root().has(key);
        boolean entryDeclares = entry != null && entry.has(key);
        if (pluginDeclares) {
            reader.componentPaths(plugin.root().get(key), plugin, "/" + key, out);
        }
        if (entryDeclares) {
            reader.componentPaths(entry.get(key), manifest, entryPointer + "/" + key, out);
        }
        if (!pluginDeclares && !(plugin == null && entryDeclares)) {
            reader.markdownUnder(join(reader.root, defaultDirectory), out);
        }
    }

    /** Per-call state: the tree, the plugin root, and the problems found so far. */
    private static final class Reader {

        private final Files files;
        private final String root;
        private final List<Problem> problems = new ArrayList<>();
        private final Map<String, HookModule> modules = new LinkedHashMap<>();
        private final List<McpCommand> bundles = new ArrayList<>();
        private final Cache cache;

        /** Declared paths already followed by this read, one set per kind of declaration. */
        private final Set<String> followed = new java.util.HashSet<>();

        private boolean firstTime(String kind, String path) {
            return path != null && followed.add(kind + "\0" + path);
        }

        /** The tree's paths under a directory, found without walking the whole tree again. */
        private java.util.Collection<String> under(String directory) {
            if (cache.paths == null) {
                cache.paths = new TreeSet<>(files.paths());
            }
            if (directory.isEmpty()) {
                return cache.paths;
            }
            // '0' is the character after '/', so this range is exactly the directory's content.
            return cache.paths.subSet(directory + "/", directory + "0");
        }

        private void add(List<Component> out, String name, String location) {
            cache.charge(1, name.length() + (long) location.length());
            out.add(new Component(name, location));
        }

        Reader(Files files, String root, Cache cache) {
            this.files = files;
            this.root = root;
            this.cache = cache;
        }

        boolean exists(String path) {
            return path != null && files.paths().contains(path);
        }

        /**
         * A JSON file of the tree, or {@code null} when it is absent or unreadable. An unreadable one
         * is a problem naming what it {@code declares} (GW_VETTING_0049, GW_VETTING_0066): every file
         * read here can declare something Claude Code runs.
         */
        @Requirements({"GW_VETTING_0049", "GW_VETTING_0066"})
        Manifest json(String path, String declares) {
            if (!exists(path)) {
                return null;
            }
            // Memoized per tree (GW_INGEST_0074): one root read under many entries parses each file once.
            JsonFile read = cache.json.computeIfAbsent(path + "\0" + declares, key -> parseJson(path, declares));
            if (read.problem() != null) {
                problems.add(read.problem());
            }
            return read.parsed();
        }

        private JsonFile parseJson(String path, String declares) {
            try {
                byte[] content = files.read(path);
                if (content == null) {
                    return new JsonFile(
                            null,
                            new Problem(path, "over the scan size limit, so its " + declares + " could not be read"));
                }
                Manifest parsed = Manifest.parse(path, content);
                if (!parsed.root().isObject()) {
                    throw new IOException("not a JSON object");
                }
                return new JsonFile(parsed, null);
            } catch (IOException | RuntimeException e) {
                return new JsonFile(
                        null,
                        new Problem(
                                path, "not valid JSON, so its " + declares + " could not be read: " + firstLine(e)));
            }
        }

        /** A command or agent path, array of paths, or command object map. */
        void componentPaths(JsonNode value, Manifest doc, String pointer, List<Component> out) {
            if (value.isString()) {
                componentPath(value.asString(""), out);
            } else if (value.isArray()) {
                for (JsonNode item : value) {
                    if (item.isString()) {
                        componentPath(item.asString(""), out);
                    }
                }
            } else if (value.isObject()) {
                value.properties().iterator().forEachRemaining(field -> {
                    JsonNode source = field.getValue().path("source");
                    String path = source.isString() ? resolve(root, source.asString("")) : null;
                    if (path != null && exists(path)) {
                        add(out, field.getKey(), path);
                    } else if (field.getValue().has("content")) {
                        problems.add(new Problem(
                                doc.locate(pointer + "/" + escape(field.getKey())),
                                "inline command content is not scanned"));
                        add(out, field.getKey(), doc.locate(pointer + "/" + escape(field.getKey())));
                    }
                });
            }
        }

        private void componentPath(String declared, List<Component> out) {
            String path = resolve(root, declared);
            // The list is shared by commands or by agents, so it names the kind (GW_INGEST_0078).
            if (path == null || !firstTime("component " + System.identityHashCode(out), path)) {
                return;
            }
            if (exists(path)) {
                if (path.endsWith(".md")) {
                    add(out, baseName(path), path);
                }
            } else {
                if (under(path).isEmpty()) {
                    problems.add(new Problem(path, "is declared and not in the snapshot, so nothing of it was read"));
                }
                markdownUnder(path, out);
            }
        }

        /** Every {@code .md} file under a directory, in tree order. */
        void markdownUnder(String directory, List<Component> out) {
            for (String path : under(directory)) {
                if (path.endsWith(".md")) {
                    add(out, baseName(path), path);
                }
            }
        }

        /** A plugin.json or marketplace-entry {@code hooks} value: a path, an inline object, or an array of both. */
        void hookDeclaration(JsonNode value, Manifest doc, String pointer, List<Hook> out) {
            if (value.isString()) {
                String path = resolve(root, value.asString(""));
                Manifest file = firstTime("hooks", path) ? json(path, "hooks") : null;
                if (file != null) {
                    hooks(
                            file.root(),
                            file,
                            "",
                            path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : "",
                            out);
                }
            } else if (value.isObject()) {
                hooks(value, doc, pointer, root, out);
            } else if (value.isArray()) {
                for (int i = 0; i < value.size(); i++) {
                    hookDeclaration(value.get(i), doc, pointer + "/" + i, out);
                }
            }
        }

        /**
         * A hooks object — {@code {"hooks": {Event: [...]}}}, {@code {"modules": [...]}}, both, or the
         * bare event map. Module paths resolve against {@code directory}, the declaring file's.
         */
        @Requirements({"GW_INGEST_0065", "GW_VETTING_0060"})
        void hooks(JsonNode value, Manifest doc, String pointer, String directory, List<Hook> out) {
            boolean wrapped = value.has("hooks") || value.has("modules");
            JsonNode events = wrapped ? MAPPER.createObjectNode() : value;
            String base = pointer;
            Iterator<Map.Entry<String, JsonNode>> fields = value.properties().iterator();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                JsonNode v = field.getValue();
                boolean recognised = switch (field.getKey()) {
                    case "hooks" -> v.isObject();
                    case "modules" ->
                        v.isArray()
                                && StreamSupport.stream(v.spliterator(), false).allMatch(JsonNode::isString);
                    case "description" -> v.isString();
                    default -> !wrapped && matcherGroups(v);
                };
                if (!recognised) {
                    unrecognised(field.getKey(), doc, pointer);
                }
            }
            if (value.path("hooks").isObject()) {
                events = value.get("hooks");
                base = pointer + "/hooks";
                String hooksPointer = base;
                events.properties().iterator().forEachRemaining(event -> {
                    if (!matcherGroups(event.getValue())) {
                        unrecognised(event.getKey(), doc, hooksPointer);
                    }
                });
            }
            String eventsPointer = base;
            events(events, "plugin", handlerPointer -> doc.locate(eventsPointer + handlerPointer), out);
            JsonNode declared = value.path("modules");
            if (declared.isArray()) {
                for (int i = 0; i < declared.size(); i++) {
                    if (declared.get(i).isString()) {
                        module(declared.get(i).asString(""), directory, doc.locate(pointer + "/modules/" + i));
                    }
                }
            }
        }

        /** An event's value: a list of matcher groups, each an object. */
        private static boolean matcherGroups(JsonNode value) {
            return value.isArray()
                    && StreamSupport.stream(value.spliterator(), false).allMatch(JsonNode::isObject);
        }

        private void unrecognised(String key, Manifest doc, String pointer) {
            problems.add(new Problem(
                    doc.locate(pointer + "/" + escape(key)),
                    "\"%s\" is not a hook declaration this reader recognises, so hooks it holds were not read"
                            .formatted(key)));
        }

        /** A declared module, read once however many declarations name it. */
        private void module(String declared, String directory, String location) {
            String path = resolve("", join(directory, declared));
            if (path == null || !(root.isEmpty() || path.startsWith(root + "/"))) {
                problems.add(new Problem(
                        location, "module '%s' resolves outside the plugin, so it was not read".formatted(declared)));
                return;
            }
            if (!modules.containsKey(path)) {
                // Memoized per tree: one root read under many entries reads each module graph once.
                String key = root + "\0" + path + "\0" + location;
                HookModule module = cache.modules.computeIfAbsent(
                        key, ignored -> HookModules.read(measured(), root, path, location));
                cache.charge(1, location.length() + (long) path.length());
                // What a module graph keeps is counted once, when it is first read.
                if (cache.measuredModules.add(key)) {
                    cache.charge(
                            module.events().size()
                                    + module.uses().size()
                                    + module.files().size()
                                    + module.unscanned().size(),
                            module.unscanned().stream()
                                    .mapToLong(problem -> problem.message().length())
                                    .sum());
                }
                modules.put(path, module);
            }
        }

        /** The tree, counting what hook modules read from it (GW_INGEST_0078). */
        private Files measured() {
            return new Files() {
                @Override
                public java.util.Collection<String> paths() {
                    return files.paths();
                }

                @Override
                public byte[] read(String path) throws IOException {
                    byte[] content = files.read(path);
                    if (content != null) {
                        cache.moduleBytes += content.length;
                        if (cache.moduleBytes > MAX_MODULE_BYTES) {
                            throw new TooMany(
                                    "the snapshot's hook modules and their imports add up to more than %d bytes"
                                            .formatted(MAX_MODULE_BYTES));
                        }
                    }
                    return content;
                }
            };
        }

        /**
         * Event → matcher groups → handlers. {@code locate} maps a pointer relative to the event
         * map, ending at the handler's decisive field, to its {@code path:line}.
         */
        void events(
                JsonNode events,
                String declaredBy,
                java.util.function.Function<String, String> locate,
                List<Hook> out) {
            if (!events.isObject()) {
                return;
            }
            events.properties().iterator().forEachRemaining(event -> {
                JsonNode groups = event.getValue();
                if (!groups.isArray()) {
                    return;
                }
                for (int g = 0; g < groups.size(); g++) {
                    JsonNode group = groups.get(g);
                    String matcher = group.path("matcher").isString()
                            ? group.get("matcher").asString("")
                            : null;
                    JsonNode handlers = group.path("hooks");
                    for (int h = 0; h < handlers.size(); h++) {
                        JsonNode handler = handlers.get(h);
                        String type = handler.path("type").asString("command");
                        String field = decisiveField(type);
                        String pointer = "/%s/%d/hooks/%d/%s".formatted(escape(event.getKey()), g, h, field);
                        String runs = runs(type, handler);
                        String location = locate.apply(pointer);
                        cache.charge(1, location.length() + (long) (runs == null ? 0 : runs.length()));
                        out.add(new Hook(event.getKey(), matcher, type, runs, location, declaredBy));
                    }
                }
            });
        }

        /** {@code .mcp.json}: the {@code mcpServers} map, or the bare map. */
        void mcpFile(Manifest file, List<Component> out, List<McpCommand> commands) {
            JsonNode servers =
                    file.root().path("mcpServers").isObject() ? file.root().get("mcpServers") : file.root();
            mcpServers(servers, file, servers == file.root() ? "" : "/mcpServers", out, commands);
        }

        void mcpDeclaration(
                JsonNode value, Manifest doc, String pointer, List<Component> out, List<McpCommand> commands) {
            if (value.isString()) {
                String declared = value.asString("");
                if (declared.endsWith(".json")) {
                    String path = resolve(root, declared);
                    Manifest file = firstTime("mcp", path) ? json(path, "MCP servers") : null;
                    if (file != null) {
                        mcpFile(file, out, commands);
                    }
                } else {
                    // A bundle (.mcpb, .dxt) or a bundle URL: one server, named by its file.
                    add(out, baseName(declared), doc.locate(pointer));
                    bundles.add(new McpCommand(baseName(declared), doc.locate(pointer), declared, List.of()));
                }
            } else if (value.isObject()) {
                mcpServers(value, doc, pointer, out, commands);
            } else if (value.isArray()) {
                for (int i = 0; i < value.size(); i++) {
                    mcpDeclaration(value.get(i), doc, pointer + "/" + i, out, commands);
                }
            }
        }

        /** A map of servers: every one is listed; a local one also yields what it runs. */
        @Requirements({"GW_VETTING_0050"})
        private void mcpServers(
                JsonNode servers, Manifest doc, String pointer, List<Component> out, List<McpCommand> commands) {
            servers.propertyNames().iterator().forEachRemaining(name -> {
                String at = pointer + "/" + escape(name);
                add(out, name, doc.locate(at));
                JsonNode server = servers.get(name);
                String type = server.path("type").asString("stdio");
                if (server.path("headersHelper").isString()) {
                    // Run locally for a remote server too.
                    String helper = server.get("headersHelper").asString("");
                    cache.charge(1, helper.length());
                    commands.add(new McpCommand(name, doc.locate(at + "/headersHelper"), helper, List.of()));
                }
                if ("stdio".equals(type) && server.path("command").isString()) {
                    List<String> args = new ArrayList<>();
                    server.path("args").forEach(arg -> args.add(arg.asString("")));
                    cache.charge(args.size(), length(args));
                    commands.add(new McpCommand(
                            name,
                            doc.locate(at + "/command"),
                            server.get("command").asString(""),
                            List.copyOf(args)));
                }
            });
        }

        /** A plugin.json or marketplace-entry {@code lspServers} value: a path, an inline map, or an array of both. */
        void lspDeclaration(JsonNode value, Manifest doc, String pointer, Lsp out) {
            if (value.isString()) {
                String path = resolve(root, value.asString(""));
                Manifest file = firstTime("lsp", path) ? json(path, "LSP servers") : null;
                if (file != null) {
                    lspServers(file.root(), file, "", out);
                }
            } else if (value.isObject()) {
                lspServers(value, doc, pointer, out);
            } else if (value.isArray()) {
                for (int i = 0; i < value.size(); i++) {
                    lspDeclaration(value.get(i), doc, pointer + "/" + i, out);
                }
            }
        }

        /**
         * A map of LSP servers. Every one is local, since Claude Code runs each as a process; an
         * entry without a {@code command} is not a server Claude Code would start.
         */
        @Requirements({"GW_INGEST_0045", "GW_VETTING_0055"})
        private void lspServers(JsonNode servers, Manifest doc, String pointer, Lsp out) {
            servers.propertyNames().iterator().forEachRemaining(name -> {
                JsonNode server = servers.get(name);
                if (!server.path("command").isString()) {
                    return;
                }
                String at = pointer + "/" + escape(name);
                List<String> args = new ArrayList<>();
                server.path("args").forEach(arg -> args.add(arg.asString("")));
                String where = doc.locate(at);
                cache.charge(1 + args.size(), name.length() + where.length() + length(args));
                out.servers().put(name, new Component(name, doc.locate(at)));
                out.commands()
                        .put(
                                name,
                                new McpCommand(
                                        name,
                                        doc.locate(at + "/command"),
                                        server.get("command").asString(""),
                                        List.copyOf(args)));
            });
        }

        /** The status line of the plugin's {@code settings.json}: a command that runs by itself. */
        void statusLine(List<Hook> out) {
            Manifest settings = json(join(root, "settings.json"), "settings");
            if (settings == null) {
                return;
            }
            JsonNode command = settings.root().path("statusLine").path("command");
            if (command.isString()) {
                String runs = command.asString("");
                String location = settings.locate("/statusLine/command");
                cache.charge(1, location.length() + (long) runs.length());
                out.add(new Hook("statusLine", null, "command", runs, location, "plugin"));
            }
        }

        /** What runs and is not read here, reported so it is never taken for nothing (GW_VETTING_0084). */
        void unreadable(Manifest plugin, JsonNode entry) {
            String monitors = join(root, "monitors/monitors.json");
            if (exists(monitors)
                    || (plugin != null && plugin.root().has("monitors"))
                    || (entry != null && entry.has("monitors"))) {
                String declaredIn = exists(monitors)
                        ? monitors
                        : plugin != null && plugin.root().has("monitors") ? join(root, PLUGIN_JSON) : MANIFEST_PATH;
                problems.add(new Problem(declaredIn, "monitors start commands, and this gateway does not read them"));
            }
            if (cache.lowered == null) {
                cache.lowered = new HashMap<>();
                for (String path : files.paths()) {
                    cache.lowered.putIfAbsent(path.toLowerCase(java.util.Locale.ROOT), path);
                }
            }
            for (String directory : List.of("commands", "agents", "skills", "hooks")) {
                String expected = join(root, directory) + "/";
                for (Map.Entry<String, String> cased : cache.lowered.entrySet()) {
                    if (cased.getKey().startsWith(expected.toLowerCase(java.util.Locale.ROOT))
                            && !cased.getValue().startsWith(expected)) {
                        problems.add(new Problem(
                                cased.getValue(),
                                "differs from '%s/' only in case, so it was not read".formatted(directory)));
                        break;
                    }
                }
            }
            for (String known : List.of(
                    PLUGIN_JSON,
                    "hooks/hooks.json",
                    ".mcp.json",
                    ".lsp.json",
                    "settings.json",
                    "monitors/monitors.json")) {
                String expected = join(root, known);
                String actual = cache.lowered.get(expected.toLowerCase(java.util.Locale.ROOT));
                if (actual != null && !exists(expected)) {
                    problems.add(
                            new Problem(actual, "differs from '%s' only in case, so it was not read".formatted(known)));
                }
            }
        }

        /** SKILL.md files under the default {@code skills/} and under every declared skills directory. */
        List<String> skillFiles(Manifest plugin, JsonNode entry) {
            Set<String> directories = new LinkedHashSet<>();
            directories.add(join(root, "skills"));
            for (JsonNode declaring : new JsonNode[] {plugin == null ? null : plugin.root(), entry}) {
                if (declaring == null) {
                    continue;
                }
                JsonNode skills = declaring.path("skills");
                Iterator<JsonNode> items = skills.isArray()
                        ? skills.values().iterator()
                        : List.of(skills).iterator();
                items.forEachRemaining(item -> {
                    String directory = item.isString() ? resolve(root, item.asString("")) : null;
                    if (directory != null) {
                        directories.add(directory);
                    }
                });
            }
            // One listing for every plugin that looks in the same directories, counted when it is made.
            List<String> listed = cache.skills.get(directories);
            if (listed != null) {
                return listed;
            }
            Set<String> skills = new LinkedHashSet<>();
            for (String directory : directories) {
                for (String path : under(directory)) {
                    if (path.endsWith("/SKILL.md") && skills.add(path)) {
                        cache.charge(1, path.length());
                    }
                }
            }
            // A plugin that is one skill keeps its SKILL.md at its root.
            String top = join(root, "SKILL.md");
            if (exists(top) && skills.add(top)) {
                cache.charge(1, top.length());
            }
            listed = List.copyOf(skills);
            cache.skills.put(directories, listed);
            return listed;
        }

        /**
         * Hooks in a skill's or agent's YAML frontmatter. Located at the first line holding the
         * handler's command text, else at the {@code hooks:} key. A malformed frontmatter block is
         * {@code skill-conformance}'s to report, not a hook problem; a file that cannot be read at all
         * is one (GW_VETTING_0066).
         */
        @Requirements({"GW_VETTING_0066", "GW_INGEST_0074"})
        void frontmatterHooks(String path, String declaredBy, List<Hook> out) {
            Frontmatter read = cache.frontmatter.computeIfAbsent(
                    path + "\0" + declaredBy, key -> parseFrontmatterHooks(path, declaredBy));
            for (Hook hook : read.hooks()) {
                cache.charge(1, hook.location().length());
            }
            out.addAll(read.hooks());
            if (read.problem() != null) {
                problems.add(read.problem());
            }
        }

        private Frontmatter parseFrontmatterHooks(String path, String declaredBy) {
            String text;
            try {
                byte[] content = files.read(path);
                text = content == null ? null : new String(content, StandardCharsets.UTF_8);
            } catch (IOException e) {
                text = null;
            }
            if (text == null) {
                return new Frontmatter(
                        List.of(),
                        new Problem(path, "over the scan size limit, so its frontmatter hooks could not be read"));
            }
            SkillFrontmatter.Parsed parsed = SkillFrontmatter.parse(text);
            // A SKILL.md's is skill-conformance's to report; nothing else reads a command's or an agent's.
            if (parsed.malformed() && !path.endsWith("SKILL.md")) {
                return new Frontmatter(
                        List.of(), new Problem(path, "its frontmatter could not be read, so its hooks were not read"));
            }
            if (parsed.fields() == null || !(parsed.fields().get("hooks") instanceof Map<?, ?>)) {
                return new Frontmatter(List.of(), null);
            }
            Object declared = parsed.fields().get("hooks");
            // YAML aliases let a few hundred bytes describe a graph with millions of paths through it,
            // and building the tree visits every one (GW_INGEST_0071): count first, within a budget.
            if (!withinBudget(declared, new int[] {MAX_FRONTMATTER_HOOK_VALUES, MAX_FRONTMATTER_HOOK_CHARACTERS})) {
                return new Frontmatter(
                        List.of(),
                        new Problem(
                                path,
                                "its hooks frontmatter is too large to read: it expands past %d values or %d characters"
                                        .formatted(MAX_FRONTMATTER_HOOK_VALUES, MAX_FRONTMATTER_HOOK_CHARACTERS)));
            }
            JsonNode events = MAPPER.valueToTree(declared);
            String[] lines = text.split("\n", -1);
            int hooksKey = lineOf(lines, n -> lines[n].startsWith("hooks:") ? n : -1);
            List<Hook> found = new ArrayList<>();
            List<Hook> located = new ArrayList<>();
            events(events, declaredBy, pointer -> path, found);
            // Only the frontmatter is searched, and each command text once (GW_INGEST_0081).
            int end = 1;
            while (end < lines.length && !lines[end].strip().equals("---")) {
                end++;
            }
            String[] head = java.util.Arrays.copyOf(lines, end);
            Map<String, Integer> linesOf = new HashMap<>();
            for (Hook hook : found) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new java.util.concurrent.CancellationException("reading was cancelled");
                }
                String needle = hook.runs();
                int line = -1;
                if (needle != null && !needle.isBlank()) {
                    line = linesOf.computeIfAbsent(needle, wanted -> {
                        String first = wanted.split(" ", 2)[0];
                        int at = lineOf(head, n -> head[n].contains(wanted) ? n : -1);
                        return at >= 0 ? at : lineOf(head, n -> head[n].contains(first) ? n : -1);
                    });
                }
                int at = line > 0 ? line : hooksKey;
                located.add(new Hook(
                        hook.event(),
                        hook.matcher(),
                        hook.type(),
                        hook.runs(),
                        at > 0 ? path + ":" + at : path,
                        declaredBy));
            }
            return new Frontmatter(List.copyOf(located), null);
        }
    }

    /** More values than any real hooks block holds, and few enough to count in a moment (GW_INGEST_0071). */
    private static final int MAX_FRONTMATTER_HOOK_VALUES = 10_000;

    /** An alias repeats a whole string for one value, so the characters are bounded too (GW_INGEST_0078). */
    private static final int MAX_FRONTMATTER_HOOK_CHARACTERS = 256 * 1024;

    /**
     * Whether {@code value} holds at most {@code budget[0]} values and {@code budget[1]} characters of
     * strings, counted through every path, as
     * building a tree from it would visit them. Stops at the first value past the budget.
     */
    @Requirements({"GW_INGEST_0071"})
    private static boolean withinBudget(Object value, int[] budget) {
        if (--budget[0] < 0) {
            return false;
        }
        if (value instanceof String text) {
            budget[1] -= text.length();
            return budget[1] >= 0;
        }
        if (value instanceof Map<?, ?> map) {
            for (Object child : map.values()) {
                if (!withinBudget(child, budget)) {
                    return false;
                }
            }
        } else if (value instanceof java.util.Collection<?> list) {
            for (Object child : list) {
                if (!withinBudget(child, budget)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static long length(List<String> values) {
        return values.stream().mapToLong(String::length).sum();
    }

    /** The first 1-based line for which {@code test} answers its own index, or -1. */
    private static int lineOf(String[] lines, IntFunction<Integer> test) {
        for (int n = 0; n < lines.length; n++) {
            if (test.apply(n) >= 0) {
                return n + 1;
            }
        }
        return -1;
    }

    /** The handler field that says what it runs, which is also where it is located. */
    private static String decisiveField(String type) {
        return switch (type) {
            case "http" -> "url";
            case "mcp_tool" -> "tool";
            case "prompt", "agent" -> "prompt";
            default -> "command";
        };
    }

    /** What a handler runs, as one line a reviewer reads: exec form joins {@code command} and {@code args}. */
    private static String runs(String type, JsonNode handler) {
        return switch (type) {
            case "http" -> handler.path("url").asString(null);
            case "mcp_tool" ->
                handler.path("server").asString("") + " " + handler.path("tool").asString("");
            case "prompt", "agent" -> handler.path("prompt").asString(null);
            default -> {
                String command = handler.path("command").asString(null);
                JsonNode args = handler.path("args");
                if (command == null || !args.isArray() || args.isEmpty()) {
                    yield command;
                }
                List<String> parts = new ArrayList<>();
                parts.add(command);
                StreamSupport.stream(args.spliterator(), false)
                        .map(JsonNode::asString)
                        .forEach(parts::add);
                yield String.join(" ", parts);
            }
        };
    }

    /**
     * {@code declared} resolved against {@code root}: {@code ./} stripped, {@code .} and {@code ..}
     * segments applied, and {@code null} for an absolute path or one that escapes the root —
     * Claude Code refuses a component path outside its plugin, so the gateway never follows one.
     */
    public static String resolve(String root, String declared) {
        if (declared == null || declared.startsWith("/") || declared.contains("\\") || declared.contains("://")) {
            return null;
        }
        Deque<String> segments = new ArrayDeque<>();
        for (String segment : declared.split("/")) {
            if (segment.isEmpty() || segment.equals(".")) {
                continue;
            }
            if (segment.equals("..")) {
                if (segments.isEmpty()) {
                    return null;
                }
                segments.removeLast();
            } else {
                segments.addLast(segment);
            }
        }
        return join(root, String.join("/", segments));
    }

    public static String join(String root, String path) {
        if (root == null || root.isEmpty()) {
            return path;
        }
        return path.isEmpty() ? root : root + "/" + path;
    }

    private static String baseName(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String parentName(String path) {
        String directory = path.substring(0, Math.max(path.lastIndexOf('/'), 0));
        return directory.substring(directory.lastIndexOf('/') + 1);
    }

    /** RFC 6901 escaping of one pointer segment. */
    private static String escape(String segment) {
        return segment.replace("~", "~0").replace("/", "~1");
    }

    private static String firstLine(Exception e) {
        String message = Objects.toString(e.getMessage(), e.getClass().getSimpleName());
        int newline = message.indexOf('\n');
        return newline < 0 ? message : message.substring(0, newline);
    }
}
