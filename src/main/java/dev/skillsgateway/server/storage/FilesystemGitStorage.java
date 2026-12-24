package dev.skillsgateway.server.storage;

import dev.skillsgateway.server.config.SkillsGatewayProperties;
import io.github.reqstool.annotations.Requirements;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.RepositoryBuilder;

public class FilesystemGitStorage implements GitStorage {

    private static final String MAIN = "main";
    private static final String SNAPSHOT_REF_PREFIX = "refs/snapshots/";
    private static final String GIT_SUFFIX = ".git";
    private static final int PUBLICATION_ATTEMPTS = 10;

    private final Path quarantineDir;
    private final Path publishedDir;
    private volatile ServedCommitRecorder recorder = ServedCommitRecorder.NONE;

    public FilesystemGitStorage(SkillsGatewayProperties properties) throws IOException {
        this.quarantineDir = properties.dataDir().resolve("quarantine");
        this.publishedDir = properties.dataDir().resolve("published");
        Files.createDirectories(quarantineDir);
        Files.createDirectories(publishedDir);
    }

    @Override
    public Set<String> marketplaces(Role role) throws IOException {
        Path dir = dir(role);
        if (!Files.isDirectory(dir)) {
            return Set.of();
        }
        try (Stream<Path> entries = Files.list(dir)) {
            return entries.filter(Files::isDirectory)
                    .map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(GIT_SUFFIX))
                    .map(name -> name.substring(0, name.length() - GIT_SUFFIX.length()))
                    .collect(java.util.stream.Collectors.toCollection(TreeSet::new));
        }
    }

    private Path dir(Role role) {
        return switch (role) {
            case QUARANTINE -> quarantineDir;
            case PUBLISHED -> publishedDir;
        };
    }

    @Override
    public Repository quarantine(String marketplace) throws IOException {
        return openOrCreate(quarantineDir.resolve(marketplace + ".git"));
    }

    @Override
    public Repository published(String marketplace) throws IOException {
        return openOrCreate(publishedDir.resolve(marketplace + ".git"));
    }

    @Override
    public Optional<Repository> publishedIfServing(String marketplace) throws IOException {
        Path path = publishedDir.resolve(marketplace + ".git");
        if (!Files.isDirectory(path)) {
            return Optional.empty();
        }
        Repository repository = open(path);
        if (repository.resolve(Constants.R_HEADS + MAIN) == null) {
            repository.close();
            return Optional.empty();
        }
        return Optional.of(repository);
    }

    @Override
    @Requirements({"GW_FACADE_0011"})
    public boolean unpublish(String marketplace, String sha) throws IOException {
        Path path = publishedDir.resolve(marketplace + ".git");
        if (!Files.isDirectory(path)) {
            return false;
        }
        try (Repository repository = open(path)) {
            Map<String, ObjectId> edits = ServedCommits.without(repository, sha);
            apply(repository, edits);
            ServedCommits.record(recorder, marketplace, edits);
            return edits.containsKey(Constants.R_HEADS + MAIN) && edits.get(Constants.R_HEADS + MAIN) == null;
        }
    }

    @Override
    @Requirements({"GW_FACADE_0045"})
    public boolean rewriteUpstreamHistory(String marketplace) throws IOException {
        Path path = publishedDir.resolve(marketplace + GIT_SUFFIX);
        if (!Files.isDirectory(path)) {
            return false;
        }
        try (Repository repository = open(path)) {
            Map<String, ObjectId> edits = ServedCommits.withoutUpstreamHistory(repository);
            apply(repository, edits);
            ServedCommits.record(recorder, marketplace, edits);
            for (Ref staged : repository.getRefDatabase().getRefsByPrefix(STAGING_REF_PREFIX)) {
                if (!edits.isEmpty()) {
                    deleteRef(repository, staged.getName());
                }
            }
            return !edits.isEmpty();
        }
    }

    @Override
    public void recordServedCommitsTo(ServedCommitRecorder recorder) {
        this.recorder = recorder;
    }

    private static void apply(Repository repository, Map<String, ObjectId> edits) throws IOException {
        for (Map.Entry<String, ObjectId> edit : edits.entrySet()) {
            if (edit.getValue() == null) {
                deleteRef(repository, edit.getKey());
            } else {
                RefTransitions.write(repository, edit.getKey(), edit.getValue());
            }
        }
    }

    @Override
    @Requirements({"GW_FACADE_0015", "GW_FACADE_0011"})
    public boolean commitPublication(String marketplace, String sha) throws IOException {
        try (Repository published = openOrCreate(publishedDir.resolve(marketplace + GIT_SUFFIX))) {
            boolean startedTheServing = published.resolve(Constants.R_HEADS + MAIN) == null;
            String pinned = SNAPSHOT_REF_PREFIX + sha;

            // RefDirectory does not perform atomic transactions, so all-or-nothing is achieved by
            // undoing rather than by the reference database: the pinned reference is the visible
            // half, and if the served tip then refuses to move it is removed again. The alternative
            // is what this change exists to delete -- a snapshot fetchable by name that the
            // marketplace does not resolve to.
            for (int attempt = 1; ; attempt++) {
                ObjectId main = published.resolve(Constants.R_HEADS + MAIN);
                Ref existing = published.exactRef(pinned);
                // A snapshot published before keeps the commit it was served as, so its ID is stable.
                ObjectId served = existing != null
                        ? existing.getObjectId()
                        : ServedCommits.compose(published, published, staged(published, sha), main, sha);
                RefTransitions.write(published, pinned, served);
                try {
                    if (!RefTransitions.compareAndSet(published, Constants.R_HEADS + MAIN, main, served)) {
                        // Another publication moved the tip: compose on the new one.
                        if (existing == null) {
                            RefTransitions.delete(published, pinned);
                        }
                        if (attempt == PUBLICATION_ATTEMPTS) {
                            // A lock nobody releases looks the same as a busy tip: give up.
                            throw new IOException("could not move %s of %s: LOCK_FAILURE"
                                    .formatted(Constants.R_HEADS + MAIN, marketplace));
                        }
                        continue;
                    }
                } catch (IOException refused) {
                    try {
                        RefTransitions.delete(published, pinned);
                    } catch (IOException leftBehind) {
                        // Both failures matter: the publication did not happen, and the estate is now
                        // holding a reference nobody asked it to serve.
                        refused.addSuppressed(leftBehind);
                    }
                    throw refused;
                }
                recorder.served(marketplace, sha, served.name());
                break;
            }
            RefTransitions.delete(published, STAGING_REF_PREFIX + sha);
            return startedTheServing;
        }
    }

    /**
     * Deletes a ref if it is there. Force is required because the ref is not being fast-forwarded
     * to anything — the whole point is that nothing replaces it.
     *
     * <p>The result is checked rather than discarded (GW_FACADE_0011). A ref update can be refused —
     * {@code LOCK_FAILURE} when another writer holds the lock, {@code IO_FAILURE} underneath it —
     * and this is the revocation path, so a refusal that returned quietly would have
     * {@code unpublish} report that a snapshot stopped being served while it is still advertised.
     * Raising is the only honest answer: the caller records revocations on the ledger, and a ledger
     * entry that disagrees with what the facade serves is worse than a failed revocation.
     */
    private static ObjectId staged(Repository published, String sha) throws IOException {
        Ref staged = published.exactRef(STAGING_REF_PREFIX + sha);
        if (staged == null) {
            throw new IOException("snapshot %s was not staged".formatted(sha));
        }
        return staged.getObjectId();
    }

    private static void deleteRef(Repository repository, String ref) throws IOException {
        RefTransitions.delete(repository, ref);
    }

    @Requirements({"GW_FACADE_0011"})
    private static Repository openOrCreate(Path path) throws IOException {
        Repository repository = open(path);
        if (!repository.getObjectDatabase().exists()) {
            repository.create(true);
            // JGit initializes bare repos with HEAD -> refs/heads/master; the gateway
            // publishes to main, and clients need HEAD to resolve for checkout. Checked, because a
            // refused link leaves a repository whose HEAD points at a branch nothing publishes to.
            RefTransitions.link(repository, Constants.HEAD, Constants.R_HEADS + MAIN);
        }
        return repository;
    }

    private static Repository open(Path path) throws IOException {
        return new RepositoryBuilder().setGitDir(path.toFile()).setBare().build();
    }
}
