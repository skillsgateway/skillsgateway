package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;

import dev.skillsgateway.server.GitHttpFixture.Entry;
import dev.skillsgateway.server.ingestion.SnapshotClosure;
import dev.skillsgateway.server.persistence.Snapshot;
import dev.skillsgateway.server.persistence.SnapshotClosureRepository;
import io.github.reqstool.annotations.SVCs;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code git-subdir} plugin sources end to end (GW_INGEST_0077 and its children): a real JGit fetch
 * from the in-process forge, then only the named subdirectory grafted, measured and recorded.
 *
 * <p>Same arrangement as {@link ExternalSourceResolutionTests}, and so the same Spring context:
 * {@link AbstractExternalSourceTest} admits {@code github,git-subdir}. Each test publishes its own
 * repository under a fresh name, because {@link GitHttpFixture#publishEntries} replaces a
 * repository's tree rather than adding to it.
 *
 * <p>Like that suite, weighted towards refusals: one happy path, then each way a path could name
 * something other than a directory the manifest's author can see in the repository.
 */
class GitSubdirResolutionTests extends AbstractExternalSourceTest {

    private static final ObjectMapper MAPPER = new JsonMapper();
    private static final AtomicInteger REPOS = new AtomicInteger();

    /** A repository whose plugin lives in {@code plugin/}, beside a development MCP config and code. */
    private static List<Entry> monorepo() {
        return List.of(
                Entry.file(".mcp.json", "{\"mcpServers\":{\"dev\":{\"command\":\"./run-dev-server\"}}}\n"),
                Entry.file("src/Main.java", "class Main {}\n"),
                Entry.file("plugin/.claude-plugin/plugin.json", "{\"name\":\"tools\"}\n"),
                Entry.file("plugin/skills/tool/SKILL.md", "# Tool\n\nA tool.\n"));
    }

    private static String repo() {
        return "acme/mono-" + REPOS.incrementAndGet();
    }

    private static String url(String ownerRepo) {
        return FORGE.baseUrl() + "/" + ownerRepo;
    }

    /** A manifest declaring one local plugin and one git-subdir source per {@code name, path} pair. */
    private static String manifest(String ownerRepo, String... namesAndPaths) {
        StringBuilder plugins =
                new StringBuilder("{\"name\": \"hello\", \"source\": \"./plugins/hello\", \"description\": \"local\"}");
        for (int i = 0; i < namesAndPaths.length; i += 2) {
            plugins.append(
                    ",\n    {\"name\": \"%s\", \"source\": {\"source\": \"git-subdir\", \"url\": \"%s\", \"path\": %s}}"
                            .formatted(
                                    namesAndPaths[i],
                                    url(ownerRepo),
                                    MAPPER.getNodeFactory()
                                            .textNode(namesAndPaths[i + 1])
                                            .toString()));
        }
        return """
                {
                  "name": "test-marketplace",
                  "owner": {"name": "Test"},
                  "plugins": [
                    %s
                  ]
                }
                """.formatted(plugins);
    }

    @Test
    @SVCs({"SVC_GW_INGEST_0077"})
    void a_git_subdir_source_grafts_only_the_subdirectory_it_names() throws Exception {
        String repo = FORGE.publishEntries(repo(), monorepo());

        Registered registered = registerAndIngest(uniqueName("sub"), createUpstream(manifest(repo, "tools", "plugin")));
        Snapshot snapshot = registered.snapshot();

        assertThat(snapshot.state()).as(snapshot.violation()).isEqualTo(Snapshot.HELD);
        String marketplace = registered.marketplace().name();
        JsonNode served = MAPPER.readTree(fileAt(marketplace, snapshot.sha(), MANIFEST_PATH));
        assertThat(served.get("plugins").get(1).get("source").asString()).isEqualTo("./_plugins/tools");
        assertThat(served.toString()).doesNotContain(FORGE.baseUrl());

        // The subdirectory's content is the plugin's root ...
        assertThat(fileAt(marketplace, snapshot.sha(), "_plugins/tools/skills/tool/SKILL.md"))
                .isEqualTo("# Tool\n\nA tool.\n");
        assertThat(fileAt(marketplace, snapshot.sha(), "_plugins/tools/.claude-plugin/plugin.json"))
                .contains("tools");
        // ... and nothing outside it is in the snapshot: not the development MCP configuration a
        // plugin loader would act on, not the code, not the subdirectory's own name.
        assertThat(pathsUnder(marketplace, snapshot.sha(), "_plugins/tools"))
                .containsExactlyInAnyOrder(
                        "_plugins/tools/.claude-plugin/plugin.json", "_plugins/tools/skills/tool/SKILL.md");
        assertThat(treeAt(marketplace, snapshot.sha(), ".mcp.json")).isNull();
        assertThat(FORGE.requestedPaths()).contains("/" + repo + "/info/refs");
    }

    @Test
    @SVCs({"SVC_GW_INGEST_0077.1"})
    void a_malformed_git_subdir_path_is_refused_before_any_request() throws Exception {
        String repo = FORGE.publishEntries(repo(), monorepo());
        Map<String, String> defects = inOrder(
                "/plugin", "absolute",
                "plugin\\tools", "backslash",
                "plug\0in", "control character",
                "plugin//skills", "empty segment",
                "./plugin", "'.' segment",
                "plugin/../src", "'..' segment",
                "plugin/", "empty segment");

        for (Map.Entry<String, String> defect : defects.entrySet()) {
            Registered registered =
                    registerAndIngest(uniqueName("sub"), createUpstream(manifest(repo, "tools", defect.getKey())));

            assertThat(registered.snapshot().state()).as(defect.getKey()).isEqualTo(Snapshot.REJECTED);
            assertThat(registered.snapshot().violation())
                    .as(defect.getKey())
                    .contains("plugin 'tools'")
                    .contains("not a plain relative path")
                    .contains(defect.getValue());
        }
        // The positive control is the happy path above, which shows the log records a fetch.
        assertThat(FORGE.requestedPaths()).isEmpty();
    }

    @Test
    @SVCs({"SVC_GW_INGEST_0077.3"})
    void a_git_subdir_path_that_does_not_name_a_directory_reached_through_directories_is_rejected() throws Exception {
        List<Entry> entries = new ArrayList<>(monorepo());
        entries.add(Entry.symlink("linked", "plugin"));
        entries.add(Entry.gitlink("vendored", "0123456789abcdef0123456789abcdef01234567"));
        String repo = FORGE.publishEntries(repo(), entries);
        Map<String, String> cases = inOrder(
                "absent", "does not exist",
                "plugin/skills/tool/SKILL.md", "is a file, not a directory",
                "src/Main.java/inner", "passes through a file at 'src/Main.java'",
                "linked", "reached through a symbolic link at 'linked'",
                "linked/skills", "reached through a symbolic link at 'linked'",
                "vendored", "reached through a submodule at 'vendored'",
                "vendored/skills", "reached through a submodule at 'vendored'");

        for (Map.Entry<String, String> path : cases.entrySet()) {
            java.nio.file.Path upstream = createUpstream(manifest(repo, "tools", path.getKey()));
            Registered registered = registerAndIngest(uniqueName("sub"), upstream);
            Snapshot snapshot = registered.snapshot();

            assertThat(snapshot.state()).as(path.getKey()).isEqualTo(Snapshot.REJECTED);
            // Rejected at the upstream commit: no composite was synthesised.
            assertThat(snapshot.sha()).as(path.getKey()).isEqualTo(headSha(upstream));
            assertThat(snapshot.violation())
                    .as(path.getKey())
                    .contains("plugin 'tools'")
                    .contains(path.getValue());
            assertThat(treeAt(registered.marketplace().name(), snapshot.sha(), "_plugins"))
                    .as(path.getKey())
                    .isNull();
            assertThat(scaffolding(registered.marketplace().name()))
                    .as(path.getKey())
                    .isEmpty();
        }
    }

    @Test
    @SVCs({"SVC_GW_INGEST_0077.2"})
    void only_the_subdirectory_is_measured_and_two_paths_into_one_repository_graft_separately() throws Exception {
        // Outside the plugins: more entries than max-objects (20000 by default) permits one source.
        // One shared blob and one shared directory tree, so the transfer stays tiny while the
        // whole-repository walk would count 101 * 201 entries.
        List<Entry> entries = new ArrayList<>();
        for (int dir = 0; dir < 101; dir++) {
            for (int file = 0; file < 200; file++) {
                entries.add(Entry.file("bulk/d%03d/f%03d.txt".formatted(dir, file), "same\n"));
            }
        }
        entries.add(Entry.file("plugins/one/skills/one/SKILL.md", "# One\n"));
        entries.add(Entry.file("plugins/two/skills/two/SKILL.md", "# Two\n"));
        entries.add(Entry.file("plugins/two/skills/two/extra.md", "extra\n"));
        String repo = FORGE.publishEntries(repo(), entries);

        Registered registered = registerAndIngest(
                uniqueName("sub"), createUpstream(manifest(repo, "one", "plugins/one", "two", "plugins/two")));
        Snapshot snapshot = registered.snapshot();

        assertThat(snapshot.state()).as(snapshot.violation()).isEqualTo(Snapshot.HELD);
        String marketplace = registered.marketplace().name();
        assertThat(pathsUnder(marketplace, snapshot.sha(), "_plugins/one"))
                .containsExactly("_plugins/one/skills/one/SKILL.md");
        assertThat(pathsUnder(marketplace, snapshot.sha(), "_plugins/two"))
                .containsExactlyInAnyOrder("_plugins/two/skills/two/SKILL.md", "_plugins/two/skills/two/extra.md");
        // One fetch for the two plugins.
        assertThat(FORGE.requestedPaths().stream()
                        .filter(path -> path.equals("/" + repo + "/info/refs"))
                        .count())
                .isEqualTo(1);

        List<SnapshotClosure.Member> members =
                closureRepository.findBySnapshot(snapshot.id()).orElseThrow().members();
        assertThat(members)
                .extracting(SnapshotClosure.Member::graftPath)
                .containsExactly("_plugins/one", "_plugins/two");
        // Each member is measured over its own subtree: skills, one/two, and the files.
        assertThat(members.get(0).objectCount()).isEqualTo(3);
        assertThat(members.get(0).inflatedBytes()).isEqualTo("# One\n".length());
        assertThat(members.get(1).objectCount()).isEqualTo(4);
        assertThat(members.get(1).inflatedBytes()).isEqualTo("# Two\n".length() + "extra\n".length());
    }

    @Test
    @SVCs({"SVC_GW_INGEST_0077.4"})
    void the_path_is_recorded_in_the_closure_and_the_composite_apart_from_the_url() throws Exception {
        String repo = FORGE.publishEntries(repo(), monorepo());

        Registered registered = registerAndIngest(uniqueName("sub"), createUpstream(manifest(repo, "tools", "plugin")));
        Snapshot snapshot = registered.snapshot();
        assertThat(snapshot.state()).as(snapshot.violation()).isEqualTo(Snapshot.HELD);

        SnapshotClosureRepository.Closure closure =
                closureRepository.findBySnapshot(snapshot.id()).orElseThrow();
        SnapshotClosure.Member member = closure.members().getFirst();
        assertThat(member.sourceType()).isEqualTo("git-subdir");
        assertThat(member.declaredPath()).isEqualTo("plugin");
        assertThat(member.declaredSource()).isEqualTo(url(repo));
        assertThat(member.cloneUrl()).isEqualTo(url(repo));
        assertThat(member.resolvedSha()).isEqualTo(FORGE.headSha(repo));
        assertThat(member.treeSha())
                .isEqualTo(treeAt(registered.marketplace().name(), snapshot.sha(), "_plugins/tools")
                        .name());
        // The recorded value digests as the value it was built from, path included.
        assertThat(closure.value().digest()).isEqualTo(closure.digest());

        assertThat(commit(registered.marketplace().name(), snapshot.sha()).getFullMessage())
                .contains("Resolved-Source: tools " + url(repo) + " " + FORGE.headSha(repo) + " path=plugin\n");
        // The blast-radius query keys on the clone URL alone, and finds it.
        assertThat(closureRepository.snapshotsContaining(url(repo), null)).contains(snapshot.id());
    }

    @Test
    @SVCs({"SVC_GW_INGEST_0077", "SVC_GW_INGEST_0077.2"})
    void a_github_and_a_git_subdir_source_on_one_repository_share_the_fetch_and_graft_their_own_trees()
            throws Exception {
        String repo = FORGE.publishEntries(repo(), monorepo());
        String manifest = """
                {
                  "name": "test-marketplace",
                  "plugins": [
                    {"name": "whole", "source": {"source": "github", "repo": "%s"}},
                    {"name": "part", "source": {"source": "git-subdir", "url": "%s", "path": "plugin"}}
                  ]
                }
                """.formatted(repo, url(repo));

        Registered registered = registerAndIngest(uniqueName("sub"), createUpstream(manifest));
        Snapshot snapshot = registered.snapshot();

        assertThat(snapshot.state()).as(snapshot.violation()).isEqualTo(Snapshot.HELD);
        String marketplace = registered.marketplace().name();
        assertThat(treeAt(marketplace, snapshot.sha(), "_plugins/whole/.mcp.json"))
                .isNotNull();
        assertThat(treeAt(marketplace, snapshot.sha(), "_plugins/part/.mcp.json"))
                .isNull();
        assertThat(treeAt(marketplace, snapshot.sha(), "_plugins/part/skills/tool/SKILL.md"))
                .isNotNull();
        assertThat(FORGE.requestedPaths().stream()
                        .filter(path -> path.equals("/" + repo + "/info/refs"))
                        .count())
                .isEqualTo(1);
    }

    private List<String> scaffolding(String marketplace) throws IOException {
        try (Repository quarantine = storage.quarantine(marketplace)) {
            return quarantine.getRefDatabase().getRefsByPrefix("refs/plugin-sources/").stream()
                    .map(Ref::getName)
                    .toList();
        }
    }

    /** Every file path under {@code directory} in the commit {@code sha}. */
    private List<String> pathsUnder(String marketplace, String sha, String directory) throws IOException {
        try (Repository quarantine = storage.quarantine(marketplace);
                RevWalk walk = new RevWalk(quarantine);
                TreeWalk tree = new TreeWalk(quarantine)) {
            RevCommit commit = walk.parseCommit(ObjectId.fromString(sha));
            tree.addTree(commit.getTree());
            tree.setRecursive(true);
            tree.setFilter(org.eclipse.jgit.treewalk.filter.PathFilter.create(directory));
            List<String> paths = new ArrayList<>();
            while (tree.next()) {
                paths.add(tree.getPathString());
            }
            return paths;
        }
    }

    private String fileAt(String marketplace, String sha, String path) throws IOException {
        ObjectId blob = treeAt(marketplace, sha, path);
        assertThat(blob).as("path %s in %s", path, sha).isNotNull();
        try (Repository quarantine = storage.quarantine(marketplace)) {
            return new String(quarantine.open(blob).getBytes(), StandardCharsets.UTF_8);
        }
    }

    /**
     * Cases in the order written. {@code Map.of} iterates in an order that differs between JVMs, so a
     * failure, or how a mutant breaks a test, would not reproduce from one run to the next.
     */
    private static Map<String, String> inOrder(String... keysAndValues) {
        Map<String, String> cases = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            cases.put(keysAndValues[i], keysAndValues[i + 1]);
        }
        return cases;
    }
}
