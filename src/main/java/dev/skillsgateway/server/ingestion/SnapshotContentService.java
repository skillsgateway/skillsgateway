package dev.skillsgateway.server.ingestion;

import dev.skillsgateway.server.persistence.Marketplace;
import dev.skillsgateway.server.persistence.MarketplaceRepository;
import dev.skillsgateway.server.persistence.Snapshot;
import dev.skillsgateway.server.persistence.SnapshotNotFoundException;
import dev.skillsgateway.server.persistence.SnapshotRepository;
import dev.skillsgateway.server.storage.GitStorage;
import dev.skillsgateway.server.vetting.SecretScanVetter;
import io.github.reqstool.annotations.Requirements;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * Read-only inventory of what a snapshot contains (GW_INGEST_0008): the plugins its manifest declares and
 * the skills found under each plugin's source tree. The future policy surface for limiting
 * individual plugins or skills hangs off this inventory.
 *
 * <p>The same inventory diffed against the marketplace's last approved snapshot (GW_INGEST_0022) is what
 * a reviewer actually decides on — the inventory says what a snapshot ships, the diff says what
 * approving it would add to what the organisation already accepted.
 */
@Service
public class SnapshotContentService {

    /** Diff status vocabulary; {@code moved} and {@code unchanged} apply to skills only. */
    private static final String ADDED = "added";

    private static final String REMOVED = "removed";
    private static final String CHANGED = "changed";
    private static final String MOVED = "moved";
    private static final String UNCHANGED = "unchanged";

    private final GitStorage storage;
    private final SnapshotRepository snapshotRepository;
    private final MarketplaceRepository marketplaceRepository;

    public SnapshotContentService(
            GitStorage storage, SnapshotRepository snapshotRepository, MarketplaceRepository marketplaceRepository) {
        this.storage = storage;
        this.snapshotRepository = snapshotRepository;
        this.marketplaceRepository = marketplaceRepository;
    }

    @Schema(description = "A skill found under a plugin's source tree")
    public record SkillInfo(
            @Schema(description = "Skill directory name") String name,

            @Schema(description = "Path of the SKILL.md within the snapshot")
            String path) {}

    @Schema(description = "A plugin declared by the marketplace manifest")
    public record PluginContent(
            @Schema(description = "Plugin name from the manifest")
            String name,

            @Schema(description = "Plugin description from the manifest")
            String description,

            @Schema(description = "Relative source path inside the marketplace repository")
            String source,

            @Schema(description = "Skills found under <source>/skills/")
            List<SkillInfo> skills,

            @Schema(description = "Commands the plugin provides (GW_INGEST_0045); empty when there are none")
            List<PluginComponents.Component> commands,

            @Schema(description = "Agents the plugin provides (GW_INGEST_0045); empty when there are none")
            List<PluginComponents.Component> agents,

            @Schema(
                    description = "Hooks the plugin declares, each with its trigger (GW_INGEST_0045): the code Claude"
                            + " Code runs without the user invoking it")
            List<PluginComponents.Hook> hooks,

            @Schema(
                    description = "Hook modules the plugin declares (GW_INGEST_0065): code Claude Code loads"
                            + " in-process for every session, with the events it registers and the interfaces it"
                            + " reaches")
            List<PluginComponents.HookModule> hookModules,

            @Schema(description = "MCP servers the plugin provides (GW_INGEST_0045); empty when there are none")
            List<PluginComponents.Component> mcpServers,

            @Schema(
                    description = "LSP servers the plugin provides (GW_INGEST_0045), each a local process Claude Code"
                            + " starts for matching files; empty when there are none")
            List<PluginComponents.Component> lspServers,

            @Schema(
                    description = "The earlier plugin entry that lists this entry's skills, when the two share a"
                            + " source; else null")
            String skillsListedBy) {

        /** A plugin with skills only: what the content diff compares, which has no use for components. */
        PluginContent(String name, String description, String source, List<SkillInfo> skills, String skillsListedBy) {
            this(
                    name,
                    description,
                    source,
                    skills,
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    skillsListedBy);
        }
    }

    @Schema(description = "What a snapshot ships: the manifest's plugins and their skills")
    public record SnapshotContent(
            @Schema(description = "Snapshot id") long snapshotId,
            @Schema(description = "Upstream commit SHA") String sha,

            @Schema(description = "held, approved, or rejected")
            String state,

            @Schema(description = "Plugins declared by the manifest")
            List<PluginContent> plugins) {}

    @Schema(description = "One skill of the snapshot or of the baseline, and how it differs")
    public record SkillDiff(
            @Schema(description = "Skill directory name") String name,

            @Schema(description = "Path of the SKILL.md; the baseline's path for a removed skill")
            String path,

            @Schema(
                    description = "How the skill differs from the baseline",
                    allowableValues = {"added", "removed", "changed", "moved", "unchanged"})
            String status,

            @Schema(description = "Plugin the skill was declared under in the baseline, when it moved; else null")
            String movedFromPlugin) {}

    @Schema(description = "One plugin of the snapshot or of the baseline, and how it differs")
    public record PluginDiff(
            @Schema(description = "Plugin name") String name,

            @Schema(description = "Plugin description; the baseline's for a removed plugin")
            String description,

            @Schema(description = "Relative source path; the baseline's for a removed plugin")
            String source,

            @Schema(
                    description = "How the plugin differs from the baseline. A plugin is changed when any skill"
                            + " under it differs or when its manifest entry does",
                    allowableValues = {"added", "removed", "changed", "unchanged"})
            String status,

            @Schema(description = "Every skill of this plugin on either side, each with its own status")
            List<SkillDiff> skills) {}

    @Schema(description = "How many skills fall into each status")
    public record DiffSummary(
            @Schema(description = "Skills the baseline does not have")
            int added,

            @Schema(description = "Skills the snapshot no longer has")
            int removed,

            @Schema(description = "Skills whose content differs")
            int changed,

            @Schema(description = "Skills that kept their content and changed plugin")
            int moved,

            @Schema(description = "Skills that are identical on both sides")
            int unchanged) {}

    @Schema(description = "A snapshot's content inventory against the marketplace's last approved snapshot")
    public record ContentDiff(
            @Schema(description = "Snapshot id") long snapshotId,
            @Schema(description = "Upstream commit SHA") String sha,

            @Schema(description = "held, approved, rejected, or revoked")
            String state,

            @Schema(description = "Id of the approved snapshot compared against, or null when none is approved")
            Long baselineSnapshotId,

            @Schema(description = "Commit SHA compared against, or null when no snapshot is approved")
            String baselineSha,

            @Schema(description = "Every plugin on either side, in manifest order, removed plugins last")
            List<PluginDiff> plugins,

            @Schema(description = "Skill counts per status") DiffSummary summary) {}

    @Requirements({"GW_INGEST_0008"})
    public SnapshotContent content(long snapshotId) {
        Snapshot snapshot =
                snapshotRepository.findById(snapshotId).orElseThrow(() -> new SnapshotNotFoundException(snapshotId));
        Marketplace marketplace = marketplace(snapshot);
        try (Repository repo = storage.quarantine(marketplace.name());
                RevWalk walk = new RevWalk(repo)) {
            RevCommit commit = walk.parseCommit(ObjectId.fromString(snapshot.sha()));
            return new SnapshotContent(snapshot.id(), snapshot.sha(), snapshot.state(), plugins(repo, commit, true));
        } catch (IOException e) {
            throw new IngestionException(
                    "cannot read content of snapshot %d (%s)".formatted(snapshotId, snapshot.sha()), e);
        }
    }

    /** The marketplaces each store holds; a store that cannot be listed holds none here. */
    @Requirements({"GW_OBSERVABILITY_0006"})
    public Map<GitStorage.Role, Set<String>> storedMarketplaces() {
        Map<GitStorage.Role, Set<String>> stored = new EnumMap<>(GitStorage.Role.class);
        for (GitStorage.Role role : List.of(GitStorage.Role.QUARANTINE, GitStorage.Role.PUBLISHED)) {
            try {
                stored.put(role, storage.marketplaces(role));
            } catch (IOException e) {
                stored.put(role, Set.of());
            }
        }
        return stored;
    }

    /**
     * The manifest's plugins and their skills at commit {@code sha} of a marketplace, addressed by
     * commit rather than by snapshot row (GW_OBSERVABILITY_0006). Quarantine is read first because
     * revocation leaves it untouched; the published repository second, because a virtual catalog
     * commit exists only there. Neither is created when absent.
     *
     * <p>{@code stored} is {@link #storedMarketplaces()}, listed once by a caller resolving many
     * commits: on the object-store backend a listing reads every key under the role.
     *
     * <p>Empty when the content cannot be resolved — the commit's objects are gone, or the
     * manifest is absent or does not parse — which a caller must report as unknown, never as
     * containing nothing. Names and paths only; no component declarations are read.
     */
    @Requirements({"GW_OBSERVABILITY_0006"})
    public Optional<List<PluginContent>> skillsAt(
            Map<GitStorage.Role, Set<String>> stored, String marketplace, String sha) {
        for (GitStorage.Role role : List.of(GitStorage.Role.QUARANTINE, GitStorage.Role.PUBLISHED)) {
            try {
                if (!stored.getOrDefault(role, Set.of()).contains(marketplace)) {
                    continue;
                }
                try (Repository repo = storage.open(role, marketplace);
                        RevWalk walk = new RevWalk(repo)) {
                    RevCommit commit = walk.parseCommit(ObjectId.fromString(sha));
                    if (readFile(repo, commit, PluginComponents.MANIFEST_PATH) != null) {
                        return Optional.of(plugins(repo, commit, false));
                    }
                }
            } catch (IOException | IllegalArgumentException e) {
                // A missing object and a malformed manifest are both IOExceptions; a SHA that is not
                // hex is the IllegalArgumentException. Each means "not resolvable here".
            }
        }
        return Optional.empty();
    }

    /**
     * The manifest's plugins with their skills, at one commit, and — when {@code withComponents} —
     * every other component each provides (GW_INGEST_0045). The diff compares skills only, so it
     * does not pay for reading component declarations.
     */
    @Requirements({"GW_INGEST_0008", "GW_INGEST_0045", "GW_INGEST_0065", "GW_INGEST_0074"})
    private static List<PluginContent> plugins(Repository repo, RevCommit commit, boolean withComponents)
            throws IOException {
        byte[] manifestBytes = readFile(repo, commit, PluginComponents.MANIFEST_PATH);
        if (manifestBytes == null) {
            return List.of();
        }
        PluginComponents.Manifest manifest =
                PluginComponents.Manifest.parse(PluginComponents.MANIFEST_PATH, manifestBytes);
        TreeFiles files = withComponents ? TreeFiles.of(repo, commit) : null;
        // Shared by every entry (GW_INGEST_0074): entries naming one root would otherwise each re-read
        // every skill file under it, entries times skills for a tree that holds each file once.
        PluginComponents.Cache cache = new PluginComponents.Cache();
        List<PluginContent> plugins = new ArrayList<>();
        JsonNode entries = manifest.root().path("plugins");
        // One walk for every plugin's skills, and each source root listed once (GW_INGEST_0074): a
        // manifest repeating one source would otherwise list its skills once per entry.
        List<String> skillFiles = skillFiles(repo, commit);
        Map<String, String> listedRoots = new HashMap<>();
        java.util.Set<String> declaredSkills = new java.util.HashSet<>();
        int readable = Math.min(entries.size(), ManifestPolicy.MAX_PLUGINS);
        for (int i = 0; i < readable; i++) {
            JsonNode plugin = entries.get(i);
            String name = plugin.path("name").asString(null);
            // Repeated once for each skill in the facts and in the diff (GW_INGEST_0080).
            if (name != null && name.length() > ManifestPolicy.MAX_PLUGIN_NAME) {
                throw new IOException(
                        "a plugin name is longer than %d characters".formatted(ManifestPolicy.MAX_PLUGIN_NAME));
            }
            String description = plugin.path("description").asString(null);
            String source =
                    plugin.path("source").isString() ? plugin.get("source").asString("") : null;
            String sharedRoot = source == null ? null : PluginComponents.normalizeRoot(source);
            boolean listedEarlier = source != null && listedRoots.containsKey(sharedRoot);
            List<SkillInfo> skills = source == null || listedEarlier ? List.of() : skills(skillFiles, source);
            String skillsListedBy = listedEarlier ? listedRoots.get(sharedRoot) : null;
            if (source != null && !skills.isEmpty()) {
                listedRoots.put(sharedRoot, Objects.toString(name, ""));
            } else if (source != null && !listedEarlier) {
                listedRoots.put(sharedRoot, null);
            }
            String root = PluginComponents.normalizeRoot(source);
            if (files == null || root == null) {
                plugins.add(new PluginContent(name, description, source, skills, skillsListedBy));
                continue;
            }
            PluginComponents.Components components;
            try {
                components = PluginComponents.read(files, root, manifest, PluginComponents.entryPointer(i), cache);
            } catch (PluginComponents.TooMany e) {
                throw new IOException(e.getMessage(), e);
            }
            // Skills declared elsewhere than skills/ count as the plugin's too (GW_VETTING_0084).
            String standard = root.isEmpty() ? "skills/" : root + "/skills/";
            List<SkillInfo> all = new ArrayList<>(skills);
            for (String path : components.skillFiles()) {
                if (!path.startsWith(standard) && path.contains("/") && declaredSkills.add(path)) {
                    String directory = path.substring(0, path.lastIndexOf('/'));
                    all.add(new SkillInfo(directory.substring(directory.lastIndexOf('/') + 1), path));
                }
            }
            plugins.add(new PluginContent(
                    name,
                    description,
                    source,
                    all,
                    components.commands(),
                    components.agents(),
                    components.hooks().stream()
                            .map(SnapshotContentService::redacted)
                            .toList(),
                    components.hookModules(),
                    components.mcpServers(),
                    components.lspServers(),
                    skillsListedBy));
        }
        return List.copyOf(plugins);
    }

    /** A hook with credentials masked in what it runs (GW_VETTING_0065): this read is open to every session. */
    @Requirements({"GW_VETTING_0065"})
    private static PluginComponents.Hook redacted(PluginComponents.Hook hook) {
        return new PluginComponents.Hook(
                hook.event(),
                hook.matcher(),
                hook.type(),
                SecretScanVetter.redact(hook.runs()),
                hook.location(),
                hook.declaredBy());
    }

    /** {@link PluginComponents.Files} over one commit's tree, indexed once and read on demand. */
    private record TreeFiles(Repository repo, Map<String, ObjectId> blobs) implements PluginComponents.Files {

        static TreeFiles of(Repository repo, RevCommit commit) throws IOException {
            Map<String, ObjectId> blobs = new java.util.LinkedHashMap<>();
            // Bounded: this read is reachable for a snapshot that was rejected for its size (GW_INGEST_0080).
            for (BoundedTree.Entry file : BoundedTree.files(repo, commit.getTree())) {
                blobs.put(file.path(), file.id());
            }
            return new TreeFiles(repo, java.util.Collections.unmodifiableMap(blobs));
        }

        @Override
        public java.util.Collection<String> paths() {
            return blobs.keySet();
        }

        @Override
        public byte[] read(String path) throws IOException {
            ObjectId blob = blobs.get(path);
            if (blob == null) {
                return null;
            }
            org.eclipse.jgit.lib.ObjectLoader loader = repo.open(blob);
            return loader.getSize() > PluginComponents.MAX_DECLARATION_BYTES ? null : loader.getBytes();
        }
    }

    /**
     * The snapshot's inventory against the marketplace's last approved snapshot (GW_INGEST_0022).
     *
     * <p>Both commits live in the same quarantine repository, so the whole comparison is one
     * repository handle and no fetch. A skill counts as changed when the git tree object of its
     * directory differs — a tree id is a recursive hash of everything under it, so an edited
     * helper script beside an untouched SKILL.md is a change, which is the answer a reviewer needs
     * even though the cheaper SKILL.md-only comparison would have said otherwise.
     *
     * <p>With nothing approved yet the answer says so: a null baseline and everything added,
     * rather than a diff that quietly looks like a review of nothing.
     */
    @Requirements({"GW_INGEST_0022"})
    public ContentDiff diff(long snapshotId) {
        Snapshot snapshot =
                snapshotRepository.findById(snapshotId).orElseThrow(() -> new SnapshotNotFoundException(snapshotId));
        Marketplace marketplace = marketplace(snapshot);
        Optional<Snapshot> baseline =
                snapshotRepository.latestApprovedByMarketplace(snapshot.marketplaceId(), snapshot.id());
        try (Repository repo = storage.quarantine(marketplace.name());
                RevWalk walk = new RevWalk(repo)) {
            Side current = side(repo, walk.parseCommit(ObjectId.fromString(snapshot.sha())));
            Side base = baseline.isPresent()
                    ? side(
                            repo,
                            walk.parseCommit(ObjectId.fromString(baseline.get().sha())))
                    : new Side(List.of(), Map.of(), Map.of());
            return compare(snapshot, baseline.orElse(null), current, base);
        } catch (IOException e) {
            throw new IngestionException(
                    "cannot diff content of snapshot %d (%s)".formatted(snapshotId, snapshot.sha()), e);
        }
    }

    /** One commit's inventory, with the tree object of every skill directory keyed plugin/skill. */
    private record Side(List<PluginContent> plugins, Map<String, ObjectId> skillTrees, Map<String, JsonNode> entries) {}

    private static Side side(Repository repo, RevCommit commit) throws IOException {
        List<PluginContent> plugins = plugins(repo, commit, false);
        Map<String, List<String>> wanted = new HashMap<>();
        for (PluginContent plugin : plugins) {
            for (SkillInfo skill : plugin.skills()) {
                String directory = skill.path().substring(0, skill.path().lastIndexOf('/'));
                wanted.computeIfAbsent(directory, key -> new ArrayList<>()).add(key(plugin.name(), skill.name()));
            }
        }
        // One walk for every skill's tree, rather than a lookup from the root for each (GW_INGEST_0081).
        Map<String, ObjectId> trees = new HashMap<>();
        try (TreeWalk tree = new TreeWalk(repo)) {
            tree.addTree(commit.getTree());
            tree.setRecursive(false);
            while (!wanted.isEmpty() && tree.next()) {
                if (tree.isSubtree()) {
                    List<String> keys = wanted.remove(tree.getPathString());
                    if (keys != null) {
                        ObjectId id = tree.getObjectId(0);
                        keys.forEach(key -> trees.put(key, id));
                    }
                    tree.enterSubtree();
                }
            }
        }
        return new Side(plugins, Map.copyOf(trees), entries(repo, commit));
    }

    private static Map<String, JsonNode> entries(Repository repo, RevCommit commit) throws IOException {
        byte[] bytes = readFile(repo, commit, PluginComponents.MANIFEST_PATH);
        Map<String, JsonNode> entries = new HashMap<>();
        if (bytes != null) {
            for (JsonNode entry : PluginComponents.Manifest.parse(PluginComponents.MANIFEST_PATH, bytes)
                    .root()
                    .path("plugins")) {
                entries.put(entry.path("name").asString(""), entry);
            }
        }
        return entries;
    }

    private static boolean repeated(List<PluginContent> plugins, String name) {
        return plugins.stream().filter(plugin -> plugin.name().equals(name)).count() > 1;
    }

    private static ContentDiff compare(Snapshot snapshot, Snapshot baseline, Side current, Side base) {
        Map<String, SkillInfo> baseSkills = skillsByKey(base);
        Map<String, SkillInfo> currentSkills = skillsByKey(current);
        Map<String, String> movedFrom = new HashMap<>();
        Set<String> movedAway = new HashSet<>();
        detectMoves(current, base, currentSkills, baseSkills, movedFrom, movedAway);

        List<PluginDiff> plugins = new ArrayList<>();
        Map<String, Integer> counts = new HashMap<>();
        for (PluginContent plugin : current.plugins()) {
            PluginContent previous = named(base.plugins(), plugin.name());
            List<SkillDiff> skills = new ArrayList<>();
            for (SkillInfo skill : plugin.skills()) {
                SkillDiff classified = classify(plugin.name(), skill, current, base, movedFrom);
                // Two plugins of one name share their skills' keys, so "unchanged" cannot be told apart.
                if (UNCHANGED.equals(classified.status()) && repeated(current.plugins(), plugin.name())) {
                    classified =
                            new SkillDiff(classified.name(), classified.path(), CHANGED, classified.movedFromPlugin());
                }
                skills.add(classified);
            }
            if (previous != null) {
                for (SkillInfo gone : previous.skills()) {
                    String key = key(previous.name(), gone.name());
                    if (!currentSkills.containsKey(key) && !movedAway.contains(key)) {
                        skills.add(new SkillDiff(gone.name(), gone.path(), REMOVED, null));
                    }
                }
            }
            String status = previous == null ? ADDED : pluginStatus(plugin, previous, skills);
            // The whole entry, so added hooks or servers count; names repeated in a manifest keep the last.
            if (UNCHANGED.equals(status)
                    && !Objects.equals(
                            current.entries().get(plugin.name()), base.entries().get(plugin.name()))) {
                status = CHANGED;
            }
            plugins.add(
                    new PluginDiff(plugin.name(), plugin.description(), plugin.source(), status, List.copyOf(skills)));
            count(counts, skills);
        }
        for (PluginContent gone : base.plugins()) {
            if (named(current.plugins(), gone.name()) != null) {
                continue;
            }
            List<SkillDiff> skills = gone.skills().stream()
                    .filter(skill -> !movedAway.contains(key(gone.name(), skill.name())))
                    .map(skill -> new SkillDiff(skill.name(), skill.path(), REMOVED, null))
                    .toList();
            plugins.add(new PluginDiff(gone.name(), gone.description(), gone.source(), REMOVED, skills));
            count(counts, skills);
        }
        return new ContentDiff(
                snapshot.id(),
                snapshot.sha(),
                snapshot.state(),
                baseline == null ? null : baseline.id(),
                baseline == null ? null : baseline.sha(),
                List.copyOf(plugins),
                new DiffSummary(
                        counts.getOrDefault(ADDED, 0),
                        counts.getOrDefault(REMOVED, 0),
                        counts.getOrDefault(CHANGED, 0),
                        counts.getOrDefault(MOVED, 0),
                        counts.getOrDefault(UNCHANGED, 0)));
    }

    /**
     * A skill that a plugin no longer declares and another plugin now does is one skill that
     * moved, not a deletion and an unrelated addition — the shape a manifest reorganisation takes.
     * Matched by name across plugins, which is the granularity the manifest itself works at, and
     * only when exactly one plugin gave the name up: an ambiguous match is left as the plain
     * add-and-remove pair rather than guessed at.
     */
    private static void detectMoves(
            Side current,
            Side base,
            Map<String, SkillInfo> currentSkills,
            Map<String, SkillInfo> baseSkills,
            Map<String, String> movedFrom,
            Set<String> movedAway) {
        for (PluginContent plugin : current.plugins()) {
            for (SkillInfo skill : plugin.skills()) {
                String key = key(plugin.name(), skill.name());
                if (baseSkills.containsKey(key)) {
                    continue;
                }
                List<String> donors = base.plugins().stream()
                        .filter(candidate -> candidate.skills().stream()
                                .anyMatch(previous -> previous.name().equals(skill.name())))
                        .map(PluginContent::name)
                        .filter(donor -> !currentSkills.containsKey(key(donor, skill.name())))
                        .filter(donor -> !movedAway.contains(key(donor, skill.name())))
                        .toList();
                if (donors.size() == 1) {
                    movedFrom.put(key, donors.getFirst());
                    movedAway.add(key(donors.getFirst(), skill.name()));
                }
            }
        }
    }

    private static SkillDiff classify(
            String plugin, SkillInfo skill, Side current, Side base, Map<String, String> movedFrom) {
        String key = key(plugin, skill.name());
        String donor = movedFrom.get(key);
        String baselineKey = donor == null ? key : key(donor, skill.name());
        if (donor == null && !base.skillTrees().containsKey(baselineKey)) {
            return new SkillDiff(skill.name(), skill.path(), ADDED, null);
        }
        boolean identical =
                Objects.equals(current.skillTrees().get(key), base.skillTrees().get(baselineKey));
        if (donor != null) {
            return new SkillDiff(skill.name(), skill.path(), identical ? MOVED : CHANGED, donor);
        }
        return new SkillDiff(skill.name(), skill.path(), identical ? UNCHANGED : CHANGED, null);
    }

    /** A plugin changed when anything under it did, or when its own manifest entry did. */
    private static String pluginStatus(PluginContent plugin, PluginContent previous, List<SkillDiff> skills) {
        boolean manifestChanged = !Objects.equals(plugin.description(), previous.description())
                || !Objects.equals(plugin.source(), previous.source());
        boolean skillChanged = skills.stream().anyMatch(skill -> !UNCHANGED.equals(skill.status()));
        return manifestChanged || skillChanged ? CHANGED : UNCHANGED;
    }

    private static Map<String, SkillInfo> skillsByKey(Side side) {
        Map<String, SkillInfo> skills = new HashMap<>();
        for (PluginContent plugin : side.plugins()) {
            for (SkillInfo skill : plugin.skills()) {
                skills.put(key(plugin.name(), skill.name()), skill);
            }
        }
        return skills;
    }

    private static void count(Map<String, Integer> counts, List<SkillDiff> skills) {
        for (SkillDiff skill : skills) {
            counts.merge(skill.status(), 1, Integer::sum);
        }
    }

    private static PluginContent named(List<PluginContent> plugins, String name) {
        return plugins.stream()
                .filter(plugin -> Objects.equals(plugin.name(), name))
                .findFirst()
                .orElse(null);
    }

    /** Keys the per-side skill maps; NUL cannot occur in a manifest name or a path component. */
    private static String key(String plugin, String skill) {
        return plugin + '\0' + skill;
    }

    private Marketplace marketplace(Snapshot snapshot) {
        return marketplaceRepository
                .findById(snapshot.marketplaceId())
                .orElseThrow(() -> new SnapshotNotFoundException(snapshot.id()));
    }

    /** Skills are directories under {@code <source>/skills/} containing a SKILL.md. */
    /** Every {@code SKILL.md} path of the commit, from one bounded walk (GW_INGEST_0072, GW_INGEST_0074). */
    @Requirements({"GW_INGEST_0074"})
    private static List<String> skillFiles(Repository repo, RevCommit commit) throws IOException {
        List<String> paths = new ArrayList<>();
        for (BoundedTree.Entry file : BoundedTree.files(repo, commit.getTree())) {
            if (file.path().endsWith("/SKILL.md")) {
                paths.add(file.path());
            }
        }
        return paths;
    }

    private static List<SkillInfo> skills(List<String> skillFiles, String source) {
        String prefix = PluginComponents.normalizeRoot(source);
        if (prefix == null) {
            return List.of();
        }
        String skillsRoot = prefix.isEmpty() ? "skills" : prefix + "/skills";
        List<SkillInfo> skills = new ArrayList<>();
        for (String path : skillFiles) {
            if (path.startsWith(skillsRoot + "/")) {
                String rest = path.substring(skillsRoot.length() + 1);
                int slash = rest.indexOf('/');
                if (slash > 0 && rest.substring(slash).equals("/SKILL.md")) {
                    skills.add(new SkillInfo(rest.substring(0, slash), path));
                }
            }
        }
        return skills;
    }

    private static byte[] readFile(Repository repo, RevCommit commit, String path) throws IOException {
        try (TreeWalk tree = TreeWalk.forPath(repo, path, commit.getTree())) {
            if (tree == null) {
                return null;
            }
            ObjectLoader loader = repo.open(tree.getObjectId(0));
            if (loader.getSize() > PluginComponents.MAX_DECLARATION_BYTES) {
                throw new IOException(path + " is larger than the gateway reads");
            }
            return loader.getBytes();
        }
    }
}
