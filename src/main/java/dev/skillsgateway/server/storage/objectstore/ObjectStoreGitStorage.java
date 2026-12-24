package dev.skillsgateway.server.storage.objectstore;

import dev.skillsgateway.server.config.SkillsGatewayProperties;
import dev.skillsgateway.server.storage.GitStorage;
import io.github.reqstool.annotations.Requirements;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.eclipse.jgit.internal.storage.dfs.DfsRepositoryDescription;
import org.eclipse.jgit.lib.Constants;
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
        String pinned = SNAPSHOT_REF_PREFIX + sha;
        String description = "revocation of %s and of the served tip while it is still that snapshot, in %s"
                .formatted(pinned, marketplace);
        return manifests.transact(description, current -> {
            Map<String, String> edits = new HashMap<>();
            if (current.ref(pinned) != null) {
                // The pinned reference is advertised in its own right, so it goes unconditionally:
                // an approved snapshot stays fetchable by name even when it is not the tip.
                edits.put(pinned, null);
            }
            boolean stoppedTheServing = sha.equals(current.ref(MAIN));
            if (stoppedTheServing) {
                edits.put(MAIN, null);
            }
            if (edits.isEmpty()) {
                return ManifestStore.Step.unchanged(false);
            }
            return new ManifestStore.Step<>(current.withRefs(edits), stoppedTheServing);
        });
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
        return manifests.transact(description, current -> {
            boolean startedTheServing = current.ref(MAIN) == null;
            Map<String, String> edits = new HashMap<>();
            edits.put(pinned, sha);
            edits.put(MAIN, sha);
            if (current.ref(staged) != null) {
                edits.put(staged, null);
            }
            return new ManifestStore.Step<>(current.withRefs(edits), startedTheServing);
        });
    }

    /** The counters this backend keeps about its own contention and caching. */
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
