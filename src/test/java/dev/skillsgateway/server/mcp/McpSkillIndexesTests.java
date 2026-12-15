package dev.skillsgateway.server.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.skillsgateway.server.storage.GitStorage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The index cache against a stand-in for storage, the boundary it reads through: it fails closed when
 * storage fails, and reads nothing once the marketplace stops being served (GW_FACADE_0037).
 */
class McpSkillIndexesTests {

    @TempDir
    Path directory;

    /** Storage whose published repository is whatever the supplier gives, for every marketplace. */
    private record StandIn(Supplier<Optional<Repository>> serving) implements GitStorage {

        @Override
        public Set<String> marketplaces(Role role) {
            return Set.of();
        }

        @Override
        public Repository quarantine(String marketplace) {
            throw new AssertionError("quarantine is never opened");
        }

        @Override
        public Repository published(String marketplace) {
            throw new AssertionError("only publishedIfServing is used");
        }

        @Override
        public Optional<Repository> publishedIfServing(String marketplace) throws IOException {
            Optional<Repository> repository = serving.get();
            if (repository == null) {
                throw new IOException("storage is down");
            }
            return repository;
        }

        @Override
        public boolean unpublish(String marketplace, String sha) {
            return false;
        }

        @Override
        public boolean commitPublication(String marketplace, String sha) {
            return false;
        }
    }

    private Repository repository(boolean withCommit) throws Exception {
        Path path = Files.createTempDirectory(directory, "repo");
        Git git =
                Git.init().setDirectory(path.toFile()).setInitialBranch("main").call();
        if (withCommit) {
            Files.createDirectories(path.resolve("skills/a"));
            Files.writeString(path.resolve("skills/a/SKILL.md"), "---\nname: a\ndescription: A.\n---\n# a\n");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("a").setSign(false).call();
        }
        return git.getRepository();
    }

    @Test
    void a_storage_failure_is_an_error_and_never_an_empty_answer() {
        McpSkillIndexes indexes = new McpSkillIndexes(new StandIn(() -> null));
        assertThatThrownBy(() -> indexes.served("acme")).isInstanceOf(UncheckedIOException.class);
        McpSkillIndex.SkillFile file = new McpSkillIndex.SkillFile("x", ObjectId.zeroId(), 0, "sha256:0");
        assertThatThrownBy(() -> indexes.read("acme", file)).isInstanceOf(UncheckedIOException.class);
    }

    @Test
    void nothing_is_served_or_read_from_a_marketplace_that_is_not_serving() throws Exception {
        Repository unborn = repository(false);
        McpSkillIndexes withoutTip = new McpSkillIndexes(new StandIn(() -> Optional.of(unborn)));
        assertThat(withoutTip.served("acme")).isEmpty();

        Repository serving = repository(true);
        boolean[] served = {true};
        McpSkillIndexes indexes =
                new McpSkillIndexes(new StandIn(() -> served[0] ? Optional.of(serving) : Optional.empty()));
        McpSkillIndex.SkillFile file = indexes.served("acme")
                .orElseThrow()
                .index()
                .skills()
                .iterator()
                .next()
                .files()
                .get("SKILL.md");
        assertThat(indexes.read("acme", file)).isPresent();
        served[0] = false;
        assertThat(indexes.served("acme")).isEmpty();
        assertThat(indexes.read("acme", file))
                .as("revoked since the index was read")
                .isEmpty();
        assertThat(indexes.withheld("acme")).isEmpty();
    }
}
