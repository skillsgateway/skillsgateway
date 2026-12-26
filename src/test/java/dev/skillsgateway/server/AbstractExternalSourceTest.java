package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;

import dev.skillsgateway.server.persistence.Snapshot;
import dev.skillsgateway.server.persistence.SnapshotClosureRepository;
import dev.skillsgateway.server.storage.GitStorage;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.Map;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * A gateway with external sources enabled against the in-process forge: the arrangement every
 * external-source suite needs (GW_INGEST_0023, GW_INGEST_0030, GW_APPROVAL_0013). Its own Spring
 * context, because enabling external sources is a deployment decision and the shared context must
 * keep the shipped default — which is what SVC_GW_INGEST_0003 pins and what {@code IngestionTests}
 * verifies is untouched.
 *
 * <p>{@code allow-private-networks} is on because the fixture is on loopback; the
 * metadata-endpoint case in {@code ExternalSourceResolutionTests} is the check that this does
 * <em>not</em> also unlock the link-local range.
 *
 * <p>The same context carries upstream credentials for the forge (GW_INGEST_0050), so {@code
 * UpstreamCredentialsIntegrationTests} can use it rather than start a context of its own: a
 * host-wide one, and one each for {@code /private/} and {@code /other/}. They change nothing for the
 * external-source suites, whose fetches never carry an upstream credential and whose forge answers
 * any request without one. Three more are GitHub App entries (GW_INGEST_0056) for {@code
 * UpstreamGitHubAppIntegrationTests}: {@code /appco/} (installation looked up), {@code /pinned/}
 * (installation 77) and {@code /deadapi/} (an API on a closed port), all minting at {@link
 * #GITHUB_API}, a second fixture playing GitHub's REST API with a key generated here.
 *
 * <p>The forge is started in a static initialiser because the context reads
 * {@code github-base-url} and the credential prefixes while it starts, and it is closed by a shutdown hook rather than an
 * {@code @AfterAll}: three suites share it, and whichever ran first must not pull it out from under
 * the others.
 */
@TestPropertySource(
        properties = {
            "skills-gateway.ingestion.external-sources.enabled=true",
            "skills-gateway.ingestion.external-sources.allowed-types=github,git-subdir",
            "skills-gateway.ingestion.external-sources.allow-private-networks=true",
            // Small enough that the fixture can exceed them, large enough for real fixture repos.
            // Declared here rather than only where they are exercised: a subclass that repeated
            // three of these four lines would be a second cache key, which is how this posture
            // came to cost two application contexts (#305).
            "skills-gateway.ingestion.external-sources.budgets.max-received-bytes=1MB",
            "skills-gateway.ingestion.external-sources.budgets.max-blob-bytes=64KB",
            "skills-gateway.ingestion.external-sources.budgets.max-redirects=2",
            "skills-gateway.ingestion.external-sources.budgets.deadline=60s"
        })
abstract class AbstractExternalSourceTest extends AbstractGatewayTest {

    protected static final GitHttpFixture FORGE = startForge();

    /** GitHub's REST API, on its own port, for the GitHub App entries. */
    protected static final GitHttpFixture GITHUB_API = startForge();

    protected static final String APP_ID = "4242";

    /** Generated per run; never committed. Served to the gateway as PKCS#1, the form GitHub issues. */
    protected static final KeyPair APP_KEY = TestKeys.rsa();

    protected static final String APP_PEM = TestKeys.pkcs1Pem(APP_KEY);

    private static final int DEAD_PORT = closedPort();

    /** Made-up tokens, one per configured prefix. */
    protected static final String HOST_TOKEN = "tok-host-5b1e0c";

    protected static final String PRIVATE_TOKEN = "tok-private-a93f27";
    protected static final String OTHER_TOKEN = "tok-other-0d64b8";

    /**
     * A loopback port bound for the whole run and never listened on, so a connection is refused. A
     * port found free and released is not closed: another test's server can take it later, as one
     * did in CI, answering the {@code /deadapi/} entry's token request with 406.
     */
    private static int closedPort() {
        try {
            Socket held = new Socket();
            held.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            return held.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static GitHttpFixture startForge() {
        try {
            GitHttpFixture forge = new GitHttpFixture();
            Runtime.getRuntime().addShutdownHook(new Thread(forge::close, "forge-shutdown"));
            return forge;
        } catch (IOException e) {
            throw new IllegalStateException("could not start the in-process forge", e);
        }
    }

    @DynamicPropertySource
    static void forgeBaseUrl(DynamicPropertyRegistry registry) {
        registry.add("skills-gateway.ingestion.external-sources.github-base-url", FORGE::baseUrl);
        String[][] credentials = {
            {FORGE.baseUrl() + "/", HOST_TOKEN},
            {FORGE.baseUrl() + "/private/", PRIVATE_TOKEN},
            {FORGE.baseUrl() + "/other", OTHER_TOKEN}
        };
        for (int i = 0; i < credentials.length; i++) {
            String entry = "skills-gateway.ingestion.upstream-credentials[" + i + "].";
            String[] credential = credentials[i];
            registry.add(entry + "url-prefix", () -> credential[0]);
            registry.add(entry + "username", () -> "sgw");
            registry.add(entry + "token", () -> credential[1]);
        }
        String[][] apps = {
            {FORGE.baseUrl() + "/appco/", "", GITHUB_API.baseUrl()},
            {FORGE.baseUrl() + "/pinned/", "77", GITHUB_API.baseUrl()},
            {FORGE.baseUrl() + "/deadapi/", "77", "http://127.0.0.1:" + DEAD_PORT}
        };
        for (int i = 0; i < apps.length; i++) {
            String entry = "skills-gateway.ingestion.upstream-credentials[" + (credentials.length + i) + "].";
            String[] app = apps[i];
            registry.add(entry + "url-prefix", () -> app[0]);
            registry.add(entry + "github-app.app-id", () -> APP_ID);
            registry.add(entry + "github-app.private-key", () -> APP_PEM);
            if (!app[1].isEmpty()) {
                registry.add(entry + "github-app.installation-id", () -> app[1]);
            }
            registry.add(entry + "github-app.api-url", () -> app[2]);
        }
    }

    @Autowired
    protected GitStorage storage;

    @Autowired
    protected SnapshotClosureRepository closureRepository;

    @Autowired
    protected JdbcClient jdbc;

    @BeforeEach
    void resetForge() {
        FORGE.reset();
        GITHUB_API.reset();
    }

    /** A marketplace manifest declaring one local plugin and one external source. */
    protected static String manifestWithExternal(String ownerRepo) {
        return """
                {
                  "name": "test-marketplace",
                  "owner": {"name": "Test"},
                  "plugins": [
                    {"name": "hello", "source": "./plugins/hello", "description": "local"},
                    {"name": "tools", "source": {"source": "github", "repo": "%s"}, "description": "external"}
                  ]
                }
                """.formatted(ownerRepo);
    }

    /** A composite snapshot, held: one external plugin {@code tools} resolved from the forge. */
    protected record Composite(Registered registered, String upstreamHead, String cloneUrl) {

        Snapshot snapshot() {
            return registered.snapshot();
        }

        String marketplace() {
            return registered.marketplace().name();
        }
    }

    protected Composite ingestComposite(String prefix) throws Exception {
        return ingestComposite(prefix, "acme/tools");
    }

    protected Composite ingestComposite(String prefix, String ownerRepo) throws Exception {
        FORGE.publish(ownerRepo, Map.of("skills/tool/SKILL.md", "# Tool\n\nA tool.\n"));
        Path upstream = createUpstream(manifestWithExternal(ownerRepo));
        String upstreamHead = headSha(upstream);
        Registered registered = registerAndIngest(uniqueName(prefix), upstream);
        assertThat(registered.snapshot().state())
                .as(registered.snapshot().violation())
                .isEqualTo(Snapshot.HELD);
        return new Composite(registered, upstreamHead, FORGE.baseUrl() + "/" + ownerRepo);
    }

    /** The tree at {@code path} in the commit {@code sha}, or null when the path is absent. */
    protected ObjectId treeAt(String marketplace, String sha, String path) throws IOException {
        try (Repository quarantine = storage.quarantine(marketplace);
                RevWalk walk = new RevWalk(quarantine)) {
            RevCommit commit = walk.parseCommit(ObjectId.fromString(sha));
            try (TreeWalk tree = TreeWalk.forPath(quarantine, path, commit.getTree())) {
                return tree == null ? null : tree.getObjectId(0);
            }
        }
    }

    protected RevCommit commit(String marketplace, String sha) throws IOException {
        try (Repository quarantine = storage.quarantine(marketplace);
                RevWalk walk = new RevWalk(quarantine)) {
            return walk.parseCommit(ObjectId.fromString(sha));
        }
    }
}
