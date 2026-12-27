package dev.skillsgateway.server.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.skillsgateway.server.storage.GitStorage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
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
        public boolean rewriteUpstreamHistory(String marketplace) {
            throw new AssertionError("nothing is rewritten");
        }

        @Override
        public void recordServedCommitsTo(dev.skillsgateway.server.storage.ServedCommitRecorder recorder) {
            throw new AssertionError("nothing is recorded");
        }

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
        McpSkillIndex.SkillFile file = new McpSkillIndex.SkillFile(ObjectId.zeroId(), 0, "sha256:0");
        McpSkillIndexes.Served served = new McpSkillIndexes.Served(
                "acme", ObjectId.zeroId().name(), ObjectId.zeroId().name(), null);
        assertThatThrownBy(() -> indexes.read(served, file)).isInstanceOf(UncheckedIOException.class);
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
        McpSkillIndexes.Served first = indexes.served("acme").orElseThrow();
        McpSkillIndex.SkillFile file =
                first.index().skills().iterator().next().files().get("SKILL.md").orElseThrow();
        assertThat(indexes.read(first, file)).isPresent();
        served[0] = false;
        assertThat(indexes.served("acme")).isEmpty();
        assertThat(indexes.read(first, file))
                .as("revoked since the index was read")
                .isEmpty();
        assertThat(indexes.withheld("acme")).isEmpty();
    }

    @Test
    void a_file_is_read_only_while_the_commit_it_was_located_in_is_the_one_served() throws Exception {
        Repository serving = repository(true);
        McpSkillIndexes indexes = new McpSkillIndexes(new StandIn(() -> Optional.of(serving)));
        McpSkillIndexes.Served located = indexes.served("acme").orElseThrow();
        McpSkillIndex.SkillFile file = located.index()
                .skills()
                .iterator()
                .next()
                .files()
                .get("SKILL.md")
                .orElseThrow();
        assertThat(indexes.read(located, file)).isPresent();

        // A revocation that serves an earlier snapshot, or a newer approval, lands between locate and read.
        Path work = serving.getWorkTree().toPath();
        Files.writeString(work.resolve("skills/a/SKILL.md"), "---\nname: a\ndescription: Newer.\n---\n# a\n");
        try (Git git = Git.wrap(serving)) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("newer").setSign(false).call();
        }

        assertThat(indexes.read(located, file))
                .as("the located commit is no longer the served one, so its blob is not read")
                .isEmpty();
        McpSkillIndexes.Served now = indexes.served("acme").orElseThrow();
        assertThat(now.sha()).isNotEqualTo(located.sha());
        assertThat(indexes.read(
                        now,
                        now.index()
                                .skills()
                                .iterator()
                                .next()
                                .files()
                                .get("SKILL.md")
                                .orElseThrow()))
                .isPresent();
    }

    @Test
    void concurrent_cold_requests_for_one_commit_build_its_index_once() throws Exception {
        int callers = 8;
        Repository serving = repository(true);
        AtomicInteger asked = new AtomicInteger();
        AtomicInteger builds = new AtomicInteger();
        McpSkillIndexes indexes = new McpSkillIndexes(
                new StandIn(() -> {
                    asked.incrementAndGet();
                    serving.incrementOpen();
                    return Optional.of(serving);
                }),
                (repository, sha) -> {
                    builds.incrementAndGet();
                    // Held until every caller has asked, so any caller that would build its own has begun to.
                    long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
                    while (asked.get() < callers && System.nanoTime() < deadline) {
                        LockSupport.parkNanos(1_000_000);
                    }
                    return McpSkillIndex.build(repository, sha);
                });
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        try {
            List<Future<McpSkillIndexes.Served>> answers = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                answers.add(pool.submit(() -> indexes.served("acme").orElseThrow()));
            }
            Set<McpSkillIndex> built = new HashSet<>();
            for (Future<McpSkillIndexes.Served> answer : answers) {
                built.add(answer.get(30, TimeUnit.SECONDS).index());
            }
            assertThat(builds.get()).as("one build, shared by every caller").isEqualTo(1);
            assertThat(built).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void the_cache_holds_one_index_per_serving_marketplace_and_drops_a_superseded_one() throws Exception {
        Repository serving = repository(true);
        boolean[] served = {true};
        McpSkillIndexes indexes =
                new McpSkillIndexes(new StandIn(() -> served[0] ? Optional.of(serving) : Optional.empty()));
        String first = indexes.served("acme").orElseThrow().sha();
        assertThat(indexes.cached()).isEqualTo(1);

        Files.writeString(
                serving.getWorkTree().toPath().resolve("skills/a/SKILL.md"), "---\nname: a\ndescription: B.\n---\n");
        try (Git git = Git.wrap(serving)) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("newer").setSign(false).call();
        }
        assertThat(indexes.served("acme").orElseThrow().sha()).isNotEqualTo(first);
        assertThat(indexes.cached())
                .as("the superseded commit's index is dropped")
                .isEqualTo(1);

        served[0] = false;
        assertThat(indexes.served("acme")).isEmpty();
        assertThat(indexes.cached())
                .as("a marketplace that serves nothing holds no index")
                .isZero();
    }

    /** Commits a new description to the served branch, moving the ref the cache reads. */
    private static String advance(Repository serving, String description) throws Exception {
        Files.writeString(
                serving.getWorkTree().toPath().resolve("skills/a/SKILL.md"),
                "---\nname: a\ndescription: " + description + "\n---\n");
        try (Git git = Git.wrap(serving)) {
            git.add().addFilepattern(".").call();
            return git.commit().setMessage(description).setSign(false).call().name();
        }
    }

    @Test
    void a_listing_is_never_answered_from_a_commit_the_ref_moved_past_while_it_was_indexed() throws Exception {
        Repository serving = repository(true);
        AtomicInteger builds = new AtomicInteger();
        String[] approved = new String[1];
        McpSkillIndexes indexes = new McpSkillIndexes(
                new StandIn(() -> {
                    serving.incrementOpen();
                    return Optional.of(serving);
                }),
                (repository, sha) -> {
                    if (builds.getAndIncrement() == 0) {
                        // A revocation or an approval lands while the first commit is being indexed.
                        try {
                            approved[0] = advance(serving, "Approved meanwhile.");
                        } catch (Exception e) {
                            throw new IOException(e);
                        }
                    }
                    return McpSkillIndex.build(repository, sha);
                });

        McpSkillIndexes.Served served = indexes.served("acme").orElseThrow();

        assertThat(served.sha())
                .as("the commit served when the answer is given")
                .isEqualTo(approved[0]);
        assertThat(served.index().skills().iterator().next().description()).isEqualTo("Approved meanwhile.");
        assertThat(indexes.cached()).isEqualTo(1);
    }

    @Test
    void a_request_still_on_a_superseded_commit_does_not_evict_the_current_index() throws Exception {
        Repository serving = repository(true);
        String superseded = serving.resolve("HEAD").name();
        AtomicInteger builds = new AtomicInteger();
        McpSkillIndexes indexes = new McpSkillIndexes(
                new StandIn(() -> {
                    serving.incrementOpen();
                    return Optional.of(serving);
                }),
                (repository, sha) -> {
                    builds.incrementAndGet();
                    return McpSkillIndex.build(repository, sha);
                });
        advance(serving, "Current.");
        McpSkillIndexes.Served current = indexes.served("acme").orElseThrow();
        assertThat(builds.get()).isEqualTo(1);

        McpSkillIndex stale = indexes.index(serving, "acme", superseded);

        assertThat(stale.skills().iterator().next().description()).isEqualTo("A.");
        assertThat(builds.get()).as("built for the stale request alone").isEqualTo(2);
        assertThat(indexes.served("acme").orElseThrow().index())
                .as("the current commit's index is still the cached one, not rebuilt")
                .isSameAs(current.index());
        assertThat(builds.get()).isEqualTo(2);
    }

    @Test
    void a_request_waits_a_bounded_time_for_another_requests_build() throws Exception {
        Repository serving = repository(true);
        CountDownLatch release = new CountDownLatch(1);
        McpSkillIndexes indexes = new McpSkillIndexes(
                new StandIn(() -> {
                    serving.incrementOpen();
                    return Optional.of(serving);
                }),
                (repository, sha) -> {
                    try {
                        release.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return McpSkillIndex.build(repository, sha);
                },
                Duration.ofMillis(100),
                McpSkillIndexes.RETRY_AFTER);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Optional<McpSkillIndexes.Served>> builder = pool.submit(() -> indexes.served("acme"));
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (indexes.cached() == 0 && System.nanoTime() < deadline) {
                LockSupport.parkNanos(1_000_000);
            }

            assertThatThrownBy(() -> indexes.served("acme"))
                    .as("a stalled build fails the waiter instead of holding its thread")
                    .isInstanceOf(UncheckedIOException.class)
                    .hasMessageContaining("still being built");

            release.countDown();
            assertThat(builder.get(30, TimeUnit.SECONDS)).isPresent();
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void a_failed_build_is_remembered_for_a_while_and_then_tried_again() throws Exception {
        Repository serving = repository(true);
        AtomicInteger builds = new AtomicInteger();
        McpSkillIndexes.Builder failing = (repository, sha) -> {
            builds.incrementAndGet();
            throw new StackOverflowError("a frontmatter deep enough to overflow the stack");
        };
        StandIn storage = new StandIn(() -> {
            serving.incrementOpen();
            return Optional.of(serving);
        });

        McpSkillIndexes remembering = new McpSkillIndexes(storage, failing, Duration.ofSeconds(1), Duration.ofHours(1));
        for (int request = 0; request < 3; request++) {
            assertThatThrownBy(() -> remembering.served("acme"))
                    .as("an index that cannot be built is an error, never an empty answer")
                    .isInstanceOf(UncheckedIOException.class);
        }
        assertThat(builds.get()).as("not rebuilt by every request").isEqualTo(1);

        builds.set(0);
        McpSkillIndexes retrying = new McpSkillIndexes(storage, failing, Duration.ofSeconds(1), Duration.ZERO);
        for (int request = 0; request < 3; request++) {
            assertThatThrownBy(() -> retrying.served("acme")).isInstanceOf(UncheckedIOException.class);
        }
        assertThat(builds.get())
                .as("tried again once the failure is old enough")
                .isEqualTo(3);
    }
}
