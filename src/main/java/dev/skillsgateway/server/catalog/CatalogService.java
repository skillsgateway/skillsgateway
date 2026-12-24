package dev.skillsgateway.server.catalog;

import dev.skillsgateway.server.admin.AdminAuditLogger;
import dev.skillsgateway.server.config.Json;
import dev.skillsgateway.server.config.SkillsGatewayProperties;
import dev.skillsgateway.server.observability.GatewayMetrics;
import dev.skillsgateway.server.persistence.ActorType;
import dev.skillsgateway.server.persistence.Marketplace;
import dev.skillsgateway.server.persistence.MarketplaceName;
import dev.skillsgateway.server.persistence.MarketplaceRepository;
import dev.skillsgateway.server.storage.GitObjectTransfer;
import dev.skillsgateway.server.storage.GitStorage;
import dev.skillsgateway.server.storage.RefTransitions;
import dev.skillsgateway.server.storage.ServedCommits;
import dev.skillsgateway.server.storage.ServedContentChangedEvent;
import io.github.reqstool.annotations.Requirements;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.TreeFormatter;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The global virtual catalog (GW_FACADE_0003–GW_FACADE_0005): one synthesized repository, served by the ordinary
 * facade under the reserved name, whose tree vendors the currently served snapshot of every
 * marketplace under a subdirectory and merges their manifests into one.
 *
 * <p>Strictly derived content: the rebuild reads only {@code refs/heads/main} of each published
 * repository — the same ref the facade serves — so the catalog cannot disagree with the facade and
 * nothing held, rejected, or revoked can enter it. Each catalog commit is parentless, so a
 * retracted constituent is unreachable from every advertised catalog ref the moment the next
 * rebuild lands.
 */
@Service
public class CatalogService {

    private static final Logger log = LoggerFactory.getLogger(CatalogService.class);
    private static final String MANIFEST_DIR = ".claude-plugin";
    private static final String MANIFEST_FILE = "marketplace.json";
    private static final String MANIFEST_PATH = MANIFEST_DIR + "/" + MANIFEST_FILE;
    private static final String MAIN = Constants.R_HEADS + "main";
    private static final String INTERNAL_REF_PREFIX = "refs/catalog/";
    private static final String COLLISION_LINE = "collision ";
    private static final ObjectMapper MAPPER = Json.MAPPER;

    /** The gateway's own name on a ledger entry it writes about its own derived catalog. */
    public static final String ACTOR = "catalog-builder";

    private final GitStorage storage;
    private final MarketplaceRepository marketplaceRepository;
    private final SkillsGatewayProperties.Catalog properties;
    private final AdminAuditLogger auditLogger;
    private final GatewayMetrics metrics;
    private final Object rebuildLock = new Object();

    /** How many times a rebuild recomposes after losing the race to commit before it gives up. */
    private static final int MAX_REBUILD_ATTEMPTS = 5;

    @Autowired(required = false)
    private ApplicationEventPublisher events;

    public CatalogService(
            GitStorage storage,
            MarketplaceRepository marketplaceRepository,
            SkillsGatewayProperties properties,
            AdminAuditLogger auditLogger,
            GatewayMetrics metrics) {
        this.storage = storage;
        this.marketplaceRepository = marketplaceRepository;
        this.properties = properties.catalog();
        this.auditLogger = auditLogger;
        this.metrics = metrics;
    }

    /** One name claimed by one marketplace, already rewritten, held until every claim is in. */
    private record Claim(String marketplace, ObjectNode entry) {}

    @Schema(description = "One marketplace inside the served catalog revision")
    public record Constituent(
            @Schema(description = "Marketplace name; also its subdirectory in the catalog")
            String marketplace,

            @Schema(description = "Upstream commit SHA of its served snapshot")
            String sha) {}

    @Schema(description = "The catalog revision the facade is serving")
    public record CatalogInfo(
            @Schema(
                    description = "The catalog's configured name: its facade path segment, and a valid token"
                            + " scope (GW_AUTH_0082)")
            String name,

            @Schema(description = "Catalog commit SHA") String sha,

            @Schema(description = "When this revision was generated")
            Instant generatedAt,

            @Schema(description = "Served marketplaces vendored into this revision")
            List<Constituent> constituents,

            @Schema(description = "Names claimed by more than one marketplace; none of them is published")
            List<Collision> collisions) {}

    @Schema(description = "A catalog plugin name more than one marketplace claims")
    public record Collision(
            @Schema(description = "The contested name, which this revision does not publish")
            String name,

            @Schema(description = "Every marketplace that claimed it, in name order")
            List<String> marketplaces) {}

    public boolean enabled() {
        return properties.enabled();
    }

    public String name() {
        return properties.name();
    }

    /**
     * Rebuild for the two publication-changing paths (GW_FACADE_0004): never lets a catalog problem fail
     * the approval or revocation that triggered it.
     */
    @Requirements({"GW_FACADE_0004"})
    public void rebuildQuietly() {
        if (!properties.enabled()) {
            return;
        }
        try {
            rebuild();
        } catch (IOException | RuntimeException e) {
            log.error("virtual catalog rebuild failed; POST /api/catalog/rebuild repairs on demand", e);
        }
    }

    /**
     * The rebuild after content was withdrawn. The catalog it could not replace still holds that
     * content, so on a failure it stops being served until a rebuild succeeds (GW_APPROVAL_0048).
     */
    @Requirements({"GW_APPROVAL_0048"})
    public void rebuildAfterWithdrawal() {
        if (!properties.enabled()) {
            return;
        }
        try {
            rebuild();
        } catch (IOException | RuntimeException e) {
            log.error(
                    "virtual catalog rebuild after a withdrawal failed; the catalog serves nothing until"
                            + " POST /api/catalog/rebuild succeeds",
                    e);
            stopServing();
        }
    }

    private void stopServing() {
        try {
            Optional<Repository> serving = storage.publishedIfServing(properties.name());
            if (serving.isPresent()) {
                try (Repository catalog = serving.get()) {
                    ObjectId tip = catalog.resolve(MAIN);
                    if (tip != null) {
                        storage.unpublish(properties.name(), tip.name());
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            log.error("the virtual catalog could not be taken off the wire either", e);
        }
    }

    /**
     * Synthesizes one parentless catalog commit from what every marketplace is serving right now
     * and moves the catalog's {@code main} to it (GW_FACADE_0003). Serialized on this instance. Across
     * instances the move is conditional on the revision the rebuild started from (GW_FACADE_0035), and a
     * rebuild that lost the race recomposes from the state as it is now, so the last writer is always
     * one that read the current served state.
     */
    @Requirements({"GW_FACADE_0003", "GW_FACADE_0004", "GW_FACADE_0035"})
    public CatalogInfo rebuild() throws IOException {
        synchronized (rebuildLock) {
            try (Repository catalog = storage.published(properties.name())) {
                for (int attempt = 1; ; attempt++) {
                    // Read before any constituent (GW_FACADE_0035): the commit below lands only if no other
                    // rebuild, on this instance or another, moved the catalog since, so a composition
                    // read before a withdrawal can never be committed over one made after it.
                    Ref startedFrom = catalog.exactRef(MAIN);
                    List<Constituent> constituents = new ArrayList<>();
                    Map<String, ObjectId> subtrees = new LinkedHashMap<>();
                    ObjectNode manifest = MAPPER.createObjectNode();
                    manifest.put("name", properties.name());
                    manifest.set("owner", MAPPER.createObjectNode().put("name", "skills-gateway"));
                    ArrayNode plugins = manifest.putArray("plugins");
                    // Every claim on every name, gathered before any of them is published: a first-wins
                    // rule cannot retract the winner when the second claimant arrives, and retracting is
                    // the whole of the fix (GW_FACADE_0029).
                    Map<String, List<Claim>> claims = new LinkedHashMap<>();

                    List<Marketplace> marketplaces = marketplaceRepository.list().stream()
                            .sorted(Comparator.comparing(Marketplace::name))
                            .toList();
                    for (Marketplace marketplace : marketplaces) {
                        Optional<Repository> serving = storage.publishedIfServing(marketplace.name());
                        if (serving.isEmpty()) {
                            continue;
                        }
                        try (Repository published = serving.get()) {
                            ObjectId tip = published.resolve(MAIN);
                            if (tip == null) {
                                continue;
                            }
                            vendor(catalog, published, marketplace.name(), tip, subtrees, claims);
                            constituents.add(
                                    new Constituent(marketplace.name(), ServedCommits.upstreamOf(published, tip)));
                        }
                    }

                    List<Collision> collisions = publishUncontested(claims, plugins);
                    beforeCommit();
                    Optional<ObjectId> commit = commitCatalog(
                            catalog,
                            subtrees,
                            manifest,
                            constituents,
                            collisions,
                            startedFrom == null ? null : startedFrom.getObjectId());
                    if (commit.isPresent()) {
                        recordConstituents(commit.get().name(), constituents);
                        pruneInternalRefs(catalog);
                        announce(collisions);
                        // A mirror of the catalog follows it like any other served name.
                        if (events != null) {
                            events.publishEvent(new ServedContentChangedEvent(name(), "catalog-rebuilt"));
                        }
                        return new CatalogInfo(name(), commit.get().name(), Instant.now(), constituents, collisions);
                    }
                    if (attempt >= MAX_REBUILD_ATTEMPTS) {
                        throw new IOException(
                                "the catalog moved under each of %d rebuild attempts".formatted(MAX_REBUILD_ATTEMPTS));
                    }
                }
            }
        }
    }

    /** So the affected-identities report can name who received a commit through this revision. */
    private void recordConstituents(String catalogSha, List<Constituent> constituents) {
        for (Constituent constituent : constituents) {
            marketplaceRepository
                    .findByName(constituent.marketplace())
                    .ifPresent(marketplace -> marketplaceRepository.recordCatalogConstituent(
                            catalogSha, marketplace.id(), constituent.sha()));
        }
    }

    /**
     * Between composing a revision and committing it: a seam for the test that another instance's
     * rebuild lands here, and nothing in production.
     */
    protected void beforeCommit() {}

    /** The revision the facade is serving, parsed back out of the catalog commit (GW_FACADE_0005). */
    @Requirements({"GW_FACADE_0005"})
    public Optional<CatalogInfo> served() throws IOException {
        Optional<Repository> serving = storage.publishedIfServing(properties.name());
        if (serving.isEmpty()) {
            return Optional.empty();
        }
        try (Repository catalog = serving.get();
                RevWalk walk = new RevWalk(catalog)) {
            ObjectId tip = catalog.resolve(MAIN);
            if (tip == null) {
                return Optional.empty();
            }
            RevCommit commit = walk.parseCommit(tip);
            List<Constituent> constituents = commit.getFullMessage()
                    .lines()
                    .map(String::strip)
                    .filter(line -> line.matches("^[a-z0-9][a-z0-9_-]* [0-9a-f]{40}$"))
                    .map(line -> {
                        String[] parts = line.split(" ");
                        return new Constituent(parts[0], parts[1]);
                    })
                    .toList();
            List<Collision> collisions = commit.getFullMessage()
                    .lines()
                    .map(String::strip)
                    .filter(line -> line.startsWith(COLLISION_LINE))
                    .map(line -> line.substring(COLLISION_LINE.length()).split(" ", 2))
                    .filter(parts -> parts.length == 2)
                    .map(parts -> new Collision(unescaped(parts[0]), List.of(parts[1].split(","))))
                    .toList();
            return Optional.of(new CatalogInfo(
                    name(), tip.name(), Instant.ofEpochSecond(commit.getCommitTime()), constituents, collisions));
        }
    }

    /**
     * The marketplaces the served catalog revision vendors, read from its tree rather than its
     * message (GW_FACADE_0043). This answers an authorization question, so it reads only what the
     * gateway alone writes: the root's subdirectories are named by {@link #rebuild} from
     * marketplace names, while the message also carries publisher-supplied plugin names on its
     * collision lines. Empty when the catalog is not served.
     */
    @Requirements({"GW_FACADE_0043"})
    public Set<String> servedConstituents() throws IOException {
        Optional<Repository> serving = storage.publishedIfServing(properties.name());
        if (serving.isEmpty()) {
            return Set.of();
        }
        try (Repository catalog = serving.get();
                RevWalk walk = new RevWalk(catalog);
                TreeWalk tree = new TreeWalk(catalog)) {
            ObjectId tip = catalog.resolve(MAIN);
            if (tip == null) {
                return Set.of();
            }
            tree.addTree(walk.parseCommit(tip).getTree());
            tree.setRecursive(false);
            Set<String> names = new TreeSet<>();
            while (tree.next()) {
                String name = tree.getNameString();
                if (tree.isSubtree() && !MANIFEST_DIR.equals(name) && MarketplaceName.isValid(name)) {
                    names.add(name);
                }
            }
            return Set.copyOf(names);
        }
    }

    /**
     * Copies one served tip's tree into the catalog repository and folds its manifest into the
     * merged one, sources rewritten into the vendored subtree. The tree alone: the catalog commit is
     * parentless, so no constituent history is ever reachable from it.
     */
    private void vendor(
            Repository catalog,
            Repository published,
            String name,
            ObjectId tip,
            Map<String, ObjectId> subtrees,
            Map<String, List<Claim>> claims)
            throws IOException {
        ObjectId tree;
        try (RevWalk walk = new RevWalk(published)) {
            tree = walk.parseCommit(tip).getTree().getId();
        }
        GitObjectTransfer.copy(published, catalog, tree);
        subtrees.put(name, tree);
        try (TreeWalk walk = TreeWalk.forPath(catalog, MANIFEST_PATH, tree)) {
            if (walk == null) {
                return;
            }
            byte[] manifestJson = catalog.open(walk.getObjectId(0)).getBytes();
            JsonNode parsed = Json.io(() -> MAPPER.readTree(manifestJson));
            for (JsonNode plugin : parsed.path("plugins")) {
                mergePlugin(name, plugin, claims);
            }
        }
    }

    /**
     * Namespaced merge (GW_FACADE_0003): names prefixed with the marketplace, sources rewritten under
     * its subdirectory. Records the claim rather than publishing it — {@link #publishUncontested}
     * decides, once every marketplace has been read.
     */
    private static void mergePlugin(String marketplace, JsonNode plugin, Map<String, List<Claim>> claims) {
        String prefixed = marketplace + "-" + plugin.path("name").asString("unnamed");
        ObjectNode merged = (ObjectNode) plugin.deepCopy();
        merged.put("name", prefixed);
        String source = plugin.path("source").asString("");
        String relative = source.startsWith("./") ? source.substring(2) : source;
        merged.put("source", "./" + marketplace + "/" + relative);
        claims.computeIfAbsent(prefixed, name -> new ArrayList<>()).add(new Claim(marketplace, merged));
    }

    /**
     * Publishes exactly the names one marketplace claims, and withholds every contested one from
     * both claimants (GW_FACADE_0029).
     *
     * <p>The prefix map is not injective — marketplace {@code a} with plugin {@code b-c} and
     * marketplace {@code a-b} with plugin {@code c} both produce {@code a-b-c} — and the rule that
     * stood here published the first in marketplace-name order. That did not merely drop the loser:
     * it served the winner's tree <em>under the name the loser's consumers install</em>, and it was
     * re-decided on every rebuild, so registering a marketplace whose name sorts earlier could
     * change what an existing install name means. Substituting one publisher's content for another's
     * is the one thing a catalog may never do. Omitting a name is legitimate; that is why both go.
     *
     * <p>Insertion order is preserved for the names that survive, so an estate with no collision
     * produces exactly the manifest it did before.
     */
    @Requirements({"GW_FACADE_0029"})
    private static List<Collision> publishUncontested(Map<String, List<Claim>> claims, ArrayNode plugins) {
        List<Collision> collisions = new ArrayList<>();
        for (Map.Entry<String, List<Claim>> claimed : claims.entrySet()) {
            List<Claim> claimants = claimed.getValue();
            if (claimants.size() == 1) {
                plugins.add(claimants.getFirst().entry());
                continue;
            }
            collisions.add(new Collision(
                    claimed.getKey(),
                    claimants.stream()
                            .map(Claim::marketplace)
                            .distinct()
                            .sorted()
                            .toList()));
        }
        return collisions.stream().sorted(Comparator.comparing(Collision::name)).toList();
    }

    /**
     * A withheld name is a plugin its publisher believes is being served, so it is reported rather
     * than only logged: one ledger entry per contested name per rebuild, and a counter. The entry
     * names the gateway itself — the collision is the gateway's finding, not the act of whoever
     * approved the snapshot that triggered the rebuild.
     */
    @Requirements({"GW_FACADE_0029"})
    private void announce(List<Collision> collisions) {
        for (Collision collision : collisions) {
            log.warn(
                    "catalog name collision: '{}' is claimed by {} and is published by none of them",
                    collision.name(),
                    collision.marketplaces());
            metrics.catalogCollision();
            auditLogger.recordAs(
                    ActorType.SYSTEM,
                    ACTOR,
                    properties.name(),
                    "catalog-name-collision",
                    collision.name() + " claimed by " + String.join(", ", collision.marketplaces()));
        }
    }

    /** One parentless commit (GW_FACADE_0004): history depth 1, so old compositions are unreachable. */
    private Optional<ObjectId> commitCatalog(
            Repository catalog,
            Map<String, ObjectId> subtrees,
            ObjectNode manifest,
            List<Constituent> constituents,
            List<Collision> collisions,
            ObjectId startedFrom)
            throws IOException {
        try (ObjectInserter inserter = catalog.newObjectInserter()) {
            byte[] manifestBytes = MAPPER.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(manifest)
                    .getBytes(StandardCharsets.UTF_8);
            ObjectId manifestBlob = inserter.insert(Constants.OBJ_BLOB, manifestBytes);
            TreeFormatter manifestDir = new TreeFormatter();
            manifestDir.append(MANIFEST_FILE, FileMode.REGULAR_FILE, manifestBlob);
            ObjectId manifestTree = inserter.insert(manifestDir);

            // Git trees must be byte-sorted; all entries here are trees, so a plain name sort is
            // canonical. ".claude-plugin" sorts before every marketplace name (lowercase alnum).
            TreeFormatter root = new TreeFormatter();
            Map<String, ObjectId> entries = new LinkedHashMap<>();
            entries.put(MANIFEST_DIR, manifestTree);
            entries.putAll(subtrees);
            entries.entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .forEach(entry -> root.append(entry.getKey(), FileMode.TREE, entry.getValue()));
            ObjectId rootTree = inserter.insert(root);

            StringBuilder message = new StringBuilder("virtual catalog\n\n");
            for (Constituent constituent : constituents) {
                message.append(constituent.marketplace())
                        .append(' ')
                        .append(constituent.sha())
                        .append('\n');
            }
            // Collisions ride in the message beside the constituents because the read endpoint
            // reconstructs from the served commit and nothing else: a withheld name that only
            // existed in the rebuild's return value would be invisible to the operator who goes
            // looking for it afterwards (GW_FACADE_0029). The keyword prefix keeps these lines out
            // of the constituent pattern, whose second field is a 40-character SHA.
            for (Collision collision : collisions) {
                message.append(COLLISION_LINE)
                        .append(escaped(collision.name()))
                        .append(' ')
                        .append(String.join(",", collision.marketplaces()))
                        .append('\n');
            }
            CommitBuilder commit = new CommitBuilder();
            commit.setTreeId(rootTree);
            PersonIdent gateway = new PersonIdent("skills-gateway", "gateway@localhost");
            commit.setAuthor(gateway);
            commit.setCommitter(gateway);
            commit.setMessage(message.toString());
            ObjectId commitId = inserter.insert(commit);
            inserter.flush();

            // Checked (GW_FACADE_0017): a refused move would have this method return a commit the facade
            // does not serve, and the rebuild endpoint report a sha nobody can fetch. Conditional on the
            // revision the composition started from (GW_FACADE_0035): empty when another rebuild moved it.
            return RefTransitions.compareAndSet(catalog, MAIN, startedFrom, commitId)
                    ? Optional.of(commitId)
                    : Optional.empty();
        }
    }

    /** A plugin name is the publisher's: written so that it cannot break out of its line or field. */
    private static String escaped(String name) {
        return name.replace("%", "%25")
                .replace("\n", "%0A")
                .replace("\r", "%0D")
                .replace(" ", "%20");
    }

    private static String unescaped(String name) {
        return name.replace("%20", " ")
                .replace("%0D", "\r")
                .replace("%0A", "\n")
                .replace("%25", "%");
    }

    /**
     * Only main stays in the catalog repository. Vendoring no longer writes {@code refs/catalog/*},
     * but a repository an earlier rebuild wrote can still hold them.
     *
     * <p>Checked (GW_FACADE_0017). The facade now advertises an allowlist, so a reference left here is no
     * longer served — but it still holds objects a later revocation should have made unreachable,
     * and a prune that reported success while leaving them is the same class of untruth as a
     * publication that did not happen.
     */
    @Requirements({"GW_FACADE_0017"})
    private static void pruneInternalRefs(Repository catalog) throws IOException {
        for (Ref ref : catalog.getRefDatabase().getRefsByPrefix(INTERNAL_REF_PREFIX)) {
            RefTransitions.delete(catalog, ref.getName());
        }
    }
}
