package dev.skillsgateway.server.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheBuilder;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.internal.storage.file.FileRepository;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The index of one commit, built from trees written entry by entry, so it sees what ingestion would
 * have refused before it got this far (GW_FACADE_0037 — Skills over MCP serving surface).
 */
class McpSkillIndexBuildTests {

    @TempDir
    Path directory;

    /** A symbolic link to {@code target}. */
    private record Link(String target) {}

    /** A submodule entry pointing at {@code commit}. */
    private record Gitlink(ObjectId commit) {}

    private static String skill(String name) {
        return "---\nname: " + name + "\ndescription: The " + name + " skill.\n---\n# " + name + "\n";
    }

    private Repository repository() throws Exception {
        Repository repository = new FileRepository(directory.resolve("repo.git").toFile());
        repository.create(true);
        return repository;
    }

    /** A commit of exactly {@code entries}, each text, a {@link Link} or a {@link Gitlink}. */
    private static String commit(Repository repository, Map<String, Object> entries) throws Exception {
        try (ObjectInserter inserter = repository.newObjectInserter()) {
            DirCache index = DirCache.newInCore();
            DirCacheBuilder builder = index.builder();
            for (Map.Entry<String, Object> entry : new TreeMap<>(entries).entrySet()) {
                DirCacheEntry file = new DirCacheEntry(entry.getKey());
                switch (entry.getValue()) {
                    case Link link -> {
                        file.setFileMode(FileMode.SYMLINK);
                        file.setObjectId(inserter.insert(
                                Constants.OBJ_BLOB, link.target().getBytes(StandardCharsets.UTF_8)));
                    }
                    case Gitlink gitlink -> {
                        file.setFileMode(FileMode.GITLINK);
                        file.setObjectId(gitlink.commit());
                    }
                    case String text -> {
                        file.setFileMode(FileMode.REGULAR_FILE);
                        file.setObjectId(inserter.insert(Constants.OBJ_BLOB, text.getBytes(StandardCharsets.UTF_8)));
                    }
                    default -> throw new IllegalArgumentException(entry.toString());
                }
                builder.add(file);
            }
            builder.finish();
            CommitBuilder commit = new CommitBuilder();
            commit.setTreeId(index.writeTree(inserter));
            PersonIdent ident = new PersonIdent("Test", "test@example.com");
            commit.setAuthor(ident);
            commit.setCommitter(ident);
            commit.setMessage("fixture");
            ObjectId id = inserter.insert(commit);
            inserter.flush();
            return id.name();
        }
    }

    @Test
    void a_symbolic_link_or_submodule_in_a_skill_is_neither_listed_nor_readable() throws Exception {
        String marker = "SECRET-OUTSIDE-THE-SKILL";
        try (Repository repository = repository()) {
            String sha = commit(
                    repository,
                    Map.of(
                            "secret.txt", marker + "\n",
                            "skills/x/SKILL.md", skill("x"),
                            "skills/x/escape", new Link("../../secret.txt"),
                            "skills/x/docs/escape.md", new Link("../../../secret.txt"),
                            "skills/x/vendor",
                                    new Gitlink(ObjectId.fromString("0123456789abcdef0123456789abcdef01234567")),
                            "skills/y/SKILL.md", new Link("../x/SKILL.md")));

            McpSkillIndex index = McpSkillIndex.build(repository, sha);

            assertThat(index.skills())
                    .as("a symbolically linked SKILL.md makes no skill")
                    .extracting(McpSkillIndex.Skill::path)
                    .containsExactly("x");
            assertThat(index.withheld()).isEmpty();
            McpSkillIndex.Skill x = index.skills().iterator().next();
            assertThat(x.files().byPath())
                    .as("the only regular file of the skill")
                    .containsOnlyKeys("SKILL.md");
            assertThat(x.files().children("")).containsExactly(new McpSkillFiles.Child("SKILL.md", false));
            for (List<String> uri :
                    List.of(List.of("x", "escape"), List.of("x", "docs", "escape.md"), List.of("x", "vendor"))) {
                McpSkillIndex.Located located = index.locate(uri).orElseThrow();
                assertThat(x.files().get(located.relative()))
                        .as("%s is not a file the index can read", uri)
                        .isEmpty();
                assertThat(x.files().isDirectory(located.relative())).isFalse();
            }
            assertThat(index.locate(List.of("y", "SKILL.md"))).isEmpty();
        }
    }

    @Test
    void a_frontmatter_whose_anchors_make_it_contain_itself_is_withheld_and_the_rest_are_served() throws Exception {
        // Vetting passes these: an unknown key is informational, and name and description are valid.
        String list = "---\nname: list\ndescription: Loops.\nloop: &a [*a]\n---\n# list\n";
        String map = "---\nname: map\ndescription: Loops.\nloop: &b {k: *b}\n---\n# map\n";
        String shared = "---\nname: shared\ndescription: Repeats.\none: &c [1]\ntwo: *c\n---\n# shared\n";
        try (Repository repository = repository()) {
            String sha = commit(
                    repository,
                    Map.of(
                            "skills/list/SKILL.md", list,
                            "skills/map/SKILL.md", map,
                            "skills/shared/SKILL.md", shared,
                            "skills/x/SKILL.md", skill("x")));

            McpSkillIndex index = McpSkillIndex.build(repository, sha);

            assertThat(index.withheld())
                    .containsExactlyInAnyOrder(
                            new McpWithheldSkill("list", McpWithheldSkill.INVALID_FRONTMATTER),
                            new McpWithheldSkill("map", McpWithheldSkill.INVALID_FRONTMATTER));
            assertThat(index.skills())
                    .as("an alias used twice without a cycle is ordinary YAML")
                    .extracting(McpSkillIndex.Skill::path)
                    .containsExactly("shared", "x");
        }
    }

    @Test
    void a_frontmatter_whose_aliases_expand_past_the_budget_is_withheld() throws Exception {
        // Twenty levels, each repeating the one below twice: forty aliases, within the loader's fifty,
        // and about a million values once written out.
        StringBuilder frontmatter = new StringBuilder("---\nname: laughs\ndescription: Expands.\nl0: &a0 [x]\n");
        for (int i = 1; i <= 20; i++) {
            frontmatter
                    .append("l")
                    .append(i)
                    .append(": &a")
                    .append(i)
                    .append(" [*a")
                    .append(i - 1)
                    .append(", *a")
                    .append(i - 1)
                    .append("]\n");
        }
        frontmatter.append("---\n# laughs\n");
        try (Repository repository = repository()) {
            String sha = commit(
                    repository,
                    Map.of("skills/laughs/SKILL.md", frontmatter.toString(), "skills/x/SKILL.md", skill("x")));

            McpSkillIndex index = McpSkillIndex.build(repository, sha);

            assertThat(index.withheld())
                    .containsExactly(new McpWithheldSkill("laughs", McpWithheldSkill.INVALID_FRONTMATTER));
            assertThat(index.skills()).extracting(McpSkillIndex.Skill::path).containsExactly("x");
        }
    }

    @Test
    void a_skill_with_a_file_no_uri_can_name_is_withheld_and_the_rest_are_served() throws Exception {
        try (Repository repository = repository()) {
            String sha = commit(
                    repository,
                    Map.of(
                            "skills/spaced/SKILL.md",
                            skill("spaced"),
                            "skills/spaced/docs/hello world.txt",
                            "hello\n",
                            "skills/accented/SKILL.md",
                            skill("accented"),
                            "skills/accented/résumé.md",
                            "cv\n",
                            "skills/x/SKILL.md",
                            skill("x"),
                            "skills/x/docs/plain-name.md",
                            "fine\n"));

            McpSkillIndex index = McpSkillIndex.build(repository, sha);

            assertThat(index.withheld())
                    .as("listed with a digest, such a file could never be read")
                    .containsExactlyInAnyOrder(
                            new McpWithheldSkill("spaced", McpWithheldSkill.INVALID_PATH),
                            new McpWithheldSkill("accented", McpWithheldSkill.INVALID_PATH));
            assertThat(index.skills()).extracting(McpSkillIndex.Skill::path).containsExactly("x");
        }
    }

    @Test
    void a_uri_of_many_segments_is_located_as_cheaply_as_a_short_one() throws Exception {
        try (Repository repository = repository()) {
            String sha = commit(repository, Map.of("skills/x/SKILL.md", skill("x")));
            McpSkillIndex index = McpSkillIndex.build(repository, sha);
            List<String> deep = java.util.Collections.nCopies(50_000, "a");

            long started = System.nanoTime();
            assertThat(index.locate(deep)).isEmpty();
            assertThat(System.nanoTime() - started)
                    .as("only prefixes as deep as the deepest skill path are tried")
                    .isLessThan(500_000_000L);

            List<String> underX = new java.util.ArrayList<>(List.of("x"));
            underX.addAll(java.util.Collections.nCopies(50_000, "a"));
            assertThat(index.locate(underX))
                    .as("a deep path under a skill still locates that skill")
                    .hasValueSatisfying(
                            located -> assertThat(located.skill().path()).isEqualTo("x"));
        }
    }

    @Test
    void a_manifest_over_the_declaration_cap_declares_no_plugin() throws Exception {
        String padding = "x".repeat(1024 * 1024 + 1);
        String manifest = """
                {"name": "big", "owner": {"name": "Test"}, "description": "%s",
                 "plugins": [{"name": "big", "source": "./plugins/big"}]}
                """.formatted(padding);
        try (Repository repository = repository()) {
            String sha = commit(
                    repository,
                    Map.of(".claude-plugin/marketplace.json", manifest, "plugins/big/skills/x/SKILL.md", skill("x")));

            McpSkillIndex index = McpSkillIndex.build(repository, sha);

            assertThat(index.skills())
                    .as("an oversized manifest is not read, so its skills are plain skills")
                    .extracting(McpSkillIndex.Skill::path)
                    .containsExactly("x");
        }
    }
}
