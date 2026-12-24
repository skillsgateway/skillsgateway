package dev.skillsgateway.server.storage.objectstore;

import dev.skillsgateway.server.config.SkillsGatewayProperties;
import dev.skillsgateway.server.storage.GitStorage;
import dev.skillsgateway.server.storage.ServedCommitRecorder;
import dev.skillsgateway.server.storage.ServedCommits;
import io.github.reqstool.annotations.Requirements;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.eclipse.jgit.internal.storage.dfs.DfsRepositoryDescription;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;

/**
 * {@link GitStorage} over an S3-compatible bucket: JGit DFS for the objects, one conditionally
 * written manifest per repository for the references.
 *
 * <p>The three repository roles are three key prefixes in one bucket, which keeps the property the
 * filesystem backend gets from three directories — quarantine is never served, the publisher's
 * origin is a third repository and not a view of quarantine — without needing three buckets.
 *
 * <p>{@link #unpublish} is where this backend is not merely equivalent to the filesystem one but
 * strictly better defined. On a filesystem it is two reference deletions with a read between them,
 * and "is the served tip still this snapshot" and "remove it" are not one operation; that has been
 * safe only because there is exactly one writer. Here the whole contract — the pinned reference
 * removed unconditionally, the served tip removed only while it is still this snapshot, and the
 * answer to which of those stopped the marketplace serving — is evaluated against one manifest and
 * committed as one conditional write. Two concurrent revocations of the same snapshot cannot both
 * report that they stopped the serving, and a revocation cannot take down a marketplace a later
 * approval has already moved on.
 */
public final class ObjectStoreGitStorage implements GitStorage, AutoCloseable {

    private static final String MAIN = Constants.R_HEADS + "main";
    private static final String SNAPSHOT_REF_PREFIX = "refs/snapshots/";

    private final ObjectStoreClient store;
    private final SkillsGatewayProperties.Cache cacheSettings;
    private final String prefix;
    private final PackCache cache;
    private final Path scratch;
    private final ObjectStoreStatistics statistics;
    private volatile ServedCommitRecorder recorder = ServedCommitRecorder.NONE;
    private volatile Instant probedAt;

    public ObjectStoreGitStorage(
            ObjectStoreClient store, SkillsGatewayProperties properties, ObjectStoreStatistics statistics)
            throws IOException {
        SkillsGatewayProperties.ObjectStore settings = properties.storage().objectStore();
        this.store = store;
        this.statistics = statistics;
        this.cacheSettings = settings.cache();
        this.prefix = normalisePrefix(settings.prefix());
        Path cacheRoot = cacheSettings.dir() != null
                ? cacheSettings.dir()
                : properties.dataDir().resolve("object-store-cache");
        this.cache = new PackCache(cacheRoot.resolve("packs"), cacheSettings.maxBytes(), statistics);
        this.scratch = cacheRoot.resolve("scratch");
    }

    /** Refuse to run against a store that cannot serialize reference transitions. */
    public void probe() throws IOException {
        store.probe(prefix);
        probedAt = Instant.now();
    }

    /**
     * When the conditional-write probe last passed, or null if it never has. Reported by the
     * health indicator rather than repeated by it: it is a property of the bucket, it gates
     * startup, and re-running it would put a write on every health poll.
     */
    public Instant probedAt() {
        return probedAt;
    }

    /**
     * The cheapest question that distinguishes "the bucket is there and we may read it" from
     * anything else: one listing of this gateway's own prefix, which needs no object to exist and
     * writes nothing.
     */
    public void checkReachable() throws IOException {
        store.ping(prefix);
    }

    /**
     * The marketplaces this role holds, read from the bucket itself: every key under the role's
     * prefix that is a repository manifest, which is the one object a repository cannot exist
     * without. Listing prefixes would also count a repository whose packs were uploaded and whose
     * manifest never was — that is a half-written repository, and a migration must not treat it
     * as one that exists.
     */
    @Override
    public Set<String> marketplaces(Role role) throws IOException {
        String rolePrefix = prefix + role.path() + "/";
        Set<String> names = new TreeSet<>();
        for (String key : store.list(rolePrefix)) {
            String rest = key.substring(rolePrefix.length());
            int slash = rest.indexOf('/');
            if (slash > 0 && rest.substring(slash + 1).equals("manifest")) {
                names.add(rest.substring(0, slash));
            }
        }
        return names;
    }

    /**
     * TEMPORARY (REMOVE-AFTER: two minor releases after the release that ships migration
     * V3__remove_hosted_marketplaces, together with FormerHostedRepositories): the repositories the
     * removed hosting feature left under this gateway's {@code hosted/} key prefix, as names. Reads one
     * listing and writes nothing; the role no longer exists, so nothing can open them.
     */
    public Set<String> formerHostedMarketplaces() throws IOException {
        String hostedPrefix = prefix + "hosted/";
        Set<String> names = new TreeSet<>();
        for (String key : store.list(hostedPrefix)) {
            String rest = key.substring(hostedPrefix.length());
            int slash = rest.indexOf('/');
            if (slash > 0 && rest.substring(slash + 1).equals("manifest")) {
                names.add(rest.substring(0, slash));
            }
        }
        return names;
    }

    /** TEMPORARY, see {@link #formerHostedMarketplaces()}: the key prefix of one former hosted repository. */
    public String formerHostedPrefix(String marketplace) {
        return prefix + "hosted/" + marketplace + "/";
    }

    @Override
    public Repository quarantine(String marketplace) throws IOException {
        return openOrCreate(Role.QUARANTINE, marketplace);
    }

    @Override
    public Repository published(String marketplace) throws IOException {
        return openOrCreate(Role.PUBLISHED, marketplace);
    }

    @Override
    public Optional<Repository> publishedIfServing(String marketplace) throws IOException {
        Optional<Repository> repository = openIfPresent(Role.PUBLISHED, marketplace);
        if (repository.isEmpty()) {
            return repository;
        }
        if (repository.get().resolve(MAIN) == null) {
            repository.get().close();
            return Optional.empty();
        }
        return repository;
    }

    @Override
    @Requirements({"GW_FACADE_0011"})
    public boolean unpublish(String marketplace, String sha) throws IOException {
        ManifestStore manifests = manifests(Role.PUBLISHED, marketplace);
        if (!manifests.exists()) {
            return false;
        }
        String description = "revocation of %s and of the history built on it, in %s"
                .formatted(SNAPSHOT_REF_PREFIX + sha, marketplace);
        try (Repository repository = repository(Role.PUBLISHED, marketplace, manifests)) {
            Edits edits = transact(manifests, repository, description, () -> ServedCommits.without(repository, sha));
            ServedCommits.record(recorder, marketplace, edits.refs());
            return edits.refs().containsKey(MAIN) && edits.refs().get(MAIN) == null;
        }
    }

    @Override
    @Requirements({"GW_FACADE_0015", "GW_FACADE_0011"})
    public boolean commitPublication(String marketplace, String sha) throws IOException {
        ManifestStore manifests = manifests(Role.PUBLISHED, marketplace);
        String pinned = SNAPSHOT_REF_PREFIX + sha;
        String staged = GitStorage.STAGING_REF_PREFIX + sha;
        String description = "publication of %s as the served tip, and the retirement of its staging reference, in %s"
                .formatted(pinned, marketplace);
        // One transition, so the pinned reference and the served tip cannot be observed apart and a
        // lost compare-and-swap costs a retry rather than half a publication.
        try (Repository repository = openOrCreate(Role.PUBLISHED, marketplace)) {
            Edits edits = transact(manifests, repository, description, () -> {
                ObjectId main = repository.resolve(MAIN);
                // A snapshot published before keeps the commit it was served as, so its ID is stable.
                Ref existing = repository.exactRef(pinned);
                ObjectId served;
                if (existing != null) {
                    served = existing.getObjectId();
                } else {
                    Ref stagedRef = repository.exactRef(staged);
                    if (stagedRef == null) {
                        throw new IOException("snapshot %s was not staged".formatted(sha));
                    }
                    served = ServedCommits.compose(repository, repository, stagedRef.getObjectId(), main, sha);
                }
                Map<String, ObjectId> refs = new LinkedHashMap<>();
                refs.put(pinned, served);
                refs.put(MAIN, served);
                if (repository.exactRef(staged) != null) {
                    refs.put(staged, null);
                }
                return refs;
            });
            ServedCommits.record(recorder, marketplace, edits.refs());
            return edits.startedTheServing();
        }
    }

    @Override
    @Requirements({"GW_FACADE_0045"})
    public boolean rewriteUpstreamHistory(String marketplace) throws IOException {
        ManifestStore manifests = manifests(Role.PUBLISHED, marketplace);
        if (!manifests.exists()) {
            return false;
        }
        String description = "removal of upstream history from " + marketplace;
        try (Repository repository = repository(Role.PUBLISHED, marketplace, manifests)) {
            Edits edits = transact(manifests, repository, description, () -> {
                Map<String, ObjectId> refs = ServedCommits.withoutUpstreamHistory(repository);
                if (!refs.isEmpty()) {
                    for (Ref staged : repository.getRefDatabase().getRefsByPrefix(GitStorage.STAGING_REF_PREFIX)) {
                        refs.put(staged.getName(), null);
                    }
                }
                return refs;
            });
            ServedCommits.record(recorder, marketplace, edits.refs());
            return !edits.refs().isEmpty();
        }
    }

    @Override
    public void recordServedCommitsTo(ServedCommitRecorder recorder) {
        this.recorder = recorder;
    }

    private static final int PLAN_ATTEMPTS = 10;

    private interface Planned {
        Map<String, ObjectId> refs() throws IOException;
    }

    private record Edits(Map<String, ObjectId> refs, boolean startedTheServing) {}

    /**
     * Plans the reference edits from the repository as read, then applies them only if the manifest
     * still holds the served tip and snapshot references the plan was made from; otherwise plans
     * again. Planning writes objects, which is why it cannot happen inside the manifest transaction.
     */
    private Edits transact(ManifestStore manifests, Repository repository, String description, Planned planned)
            throws IOException {
        for (int attempt = 0; attempt < PLAN_ATTEMPTS; attempt++) {
            repository.getRefDatabase().refresh();
            Map<String, String> before = new HashMap<>();
            Ref main = repository.exactRef(MAIN);
            before.put(MAIN, main == null ? null : main.getObjectId().name());
            for (Ref ref : repository.getRefDatabase().getRefsByPrefix(SNAPSHOT_REF_PREFIX)) {
                before.put(ref.getName(), ref.getObjectId().name());
            }
            Map<String, ObjectId> refs = planned.refs();
            Edits applied = manifests.transact(description, current -> {
                for (Map.Entry<String, String> expected : before.entrySet()) {
                    if (!Objects.equals(current.ref(expected.getKey()), expected.getValue())) {
                        return ManifestStore.Step.unchanged(null);
                    }
                }
                Edits edits = new Edits(refs, current.ref(MAIN) == null);
                if (refs.isEmpty()) {
                    return ManifestStore.Step.unchanged(edits);
                }
                Map<String, String> names = new HashMap<>();
                refs.forEach((ref, id) -> names.put(ref, id == null ? null : id.name()));
                return new ManifestStore.Step<>(current.withRefs(names), edits);
            });
            if (applied != null) {
                repository.getRefDatabase().refresh();
                return applied;
            }
        }
        throw new IOException("could not complete the " + description + ": the references kept changing");
    }

    public ObjectStoreStatistics statistics() {
        return statistics;
    }

    /**
     * Releases the store client's connection pool when the gateway shuts down. A client handed in
     * from outside — a test sharing one, say — keeps its own lifecycle and is left alone.
     */
    @Override
    public void close() throws Exception {
        if (store instanceof AutoCloseable closeable) {
            closeable.close();
        }
    }

    @Requirements({"GW_FACADE_0011"})
    private Repository openOrCreate(Role role, String marketplace) throws IOException {
        ManifestStore manifests = manifests(role, marketplace);
        // HEAD is part of the manifest rather than an object of its own, so creating a repository
        // is one create-exactly-once write — and it links HEAD to the branch the gateway publishes
        // on, not to JGit's own default, or a client could not check out what it clones.
        manifests.createIfAbsent(RepositoryManifest.created(MAIN));
        return repository(role, marketplace, manifests);
    }

    private Optional<Repository> openIfPresent(Role role, String marketplace) throws IOException {
        ManifestStore manifests = manifests(role, marketplace);
        if (!manifests.exists()) {
            return Optional.empty();
        }
        return Optional.of(repository(role, marketplace, manifests));
    }

    private ObjectStoreRepository repository(Role role, String marketplace, ManifestStore manifests) {
        return new ObjectStoreRepository(
                new DfsRepositoryDescription(role.path() + "/" + marketplace),
                store,
                manifests,
                cache,
                scratch,
                repositoryPrefix(role, marketplace) + "objects/",
                role.path() + "-" + marketplace + "-",
                cacheSettings.blockSizeBytes());
    }

    private ManifestStore manifests(Role role, String marketplace) {
        String repositoryPrefix = repositoryPrefix(role, marketplace);
        return new ManifestStore(store, repositoryPrefix + "manifest", repositoryPrefix + "wal/", statistics);
    }

    String repositoryPrefix(Role role, String marketplace) {
        return prefix + role.path() + "/" + marketplace + "/";
    }

    @Override
    public void collectGarbage(Role role, String marketplace) throws IOException {
        try (Repository repository = open(role, marketplace)) {
            new ObjectStoreMaintenance(packGrace()).compact((ObjectStoreRepository) repository);
        }
    }

    @Override
    public boolean needsUnpromptedCollection() {
        return true;
    }

    /** How long a pack nothing references is kept before its objects may be deleted. */
    Duration packGrace() {
        return cacheSettings.packGrace();
    }

    ObjectStoreClient client() {
        return store;
    }

    private static String normalisePrefix(String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return "";
        }
        String trimmed = prefix.strip();
        return trimmed.endsWith("/") ? trimmed : trimmed + "/";
    }
}
