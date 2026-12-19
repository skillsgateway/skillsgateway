package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.platform.commons.support.ReflectionSupport;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.core.annotation.MergedAnnotations.SearchStrategy;
import org.springframework.test.context.BootstrapUtils;
import org.springframework.test.context.MergedContextConfiguration;

/**
 * The suite's application-context budget, asserted rather than assumed.
 *
 * <p>Every distinct {@link MergedContextConfiguration} is a separate entry in Spring's test context
 * cache, and therefore a separate live application context — datasource pool, JGit storage,
 * embedded Tomcat. The failure behind #302 was not any single context being expensive; it was that
 * the number of distinct ones grew until the cache stopped evicting and the heap filled. Nothing in
 * the build noticed, because nothing was counting.
 *
 * <p>This is that counter. It resolves each Spring test class's merged context configuration
 * <em>without loading any context</em> — {@code buildMergedContextConfiguration()} is the same call
 * the framework makes to compute the cache key — and fails when the number of distinct keys crosses
 * the budget below.
 *
 * <p>The budget is a ratchet, not a target. Raising it is a deliberate act that says a new posture
 * genuinely cannot be expressed with an existing property set; lowering it is what #305 is for. A
 * failure here is advisory in nature — nothing is broken, the suite has simply grown a new context —
 * so the message names the property sets and points at the issue rather than merely reporting a
 * number.
 */
class ContextBudgetTests {

    /**
     * The number of distinct application contexts the suite is allowed to build.
     *
     * <p>Measured on the change that introduced this test: <b>36</b> before its consolidations,
     * <b>31</b> after. (The figures quoted in #302 and #305 — 33 and "approximately 30" — were
     * counted from annotations rather than from cache keys, which is the reason this test exists
     * and not a discrepancy to reconcile.) Raised to <b>32</b> for {@code ForgeMirrorSweepTests}
     * (#325): it needs the mirror sweep actually enabled and running on a short interval to assert
     * against the scheduled task, which {@code ForgeMirrorTests}'s disabled-sweep context cannot
     * express. Lowered to <b>29</b> by the second increment of #305, which retired the contexts of
     * {@code MachineLedgerTests}, {@code ClaimMappedRoleIsEnforcedTests} and {@code
     * ExternalConnectorRegistrationTests}. Lowered to <b>26</b> by the third increment, which moved
     * {@code OidcRegistrationConfigurationTests} onto an {@code ApplicationContextRunner}, pointed
     * {@code ConditionalWriteFidelityTests} at the shared {@code @GatewayContext}, and merged {@code
     * TokenTtlCapTests} and {@code SessionCredentialExpiryTests} onto {@code
     * AbstractCredentialLifetimeTest}. Raised to <b>27</b> for {@code IdpBearerFacadeTests} (#392).
     * Whether the facade accepts an identity-provider bearer token is a deployment decision with no
     * per-request form, and both states have to be exercised: the shared context is the "off" one —
     * that is what "off by default" means, and {@code IdpBearerDisabledTests} deliberately runs
     * there rather than bringing a context of its own. The "on" state cannot be reached from it,
     * because enabling the capability changes what beans exist at all. One context, and it buys the
     * whole negative matrix for a trust boundary. Lowered to <b>25</b> by the fourth increment, which
     * folded {@code ExternalSourceResolutionTests} into {@code AbstractExternalSourceTest} and moved
     * {@code ForwardedHeadersRelativeRedirectsTests} onto a {@code WebApplicationContextRunner}.
     * Lower it whenever the count drops; raise it only with a reason worth reading.
     */
    // 26 since bound-ledger-growth. `LedgerTrimTests` deletes rows from `fetch_log`, which every
    // suite in the shared context writes to, and its assertions turn on which export sinks are
    // enabled — state those suites own. Sharing would have meant damaging their rows or weakening
    // the negative assertions that justify a change which deletes audit evidence. The change's
    // tasks.md asked for the shared context; this is the deliberate departure, and its reason.
    // 27 since corpus-aware-vetting. The name-collision rule's enforcing default cannot run in the
    // shared context, where every suite approves the same fixture plugin into one database; its suites
    // share AbstractNameCollisionTest's context instead.
    // 28 since marketplace-auto-approval. AutoApprovalTests needs automatic approval on and the
    // re-vetting sweep enabled, which the shared context turns off so no sweep reaches other suites'
    // fixtures; its long sweep interval keeps the background tick from running during the suite.
    // 29 since idp-bearer-marketplace-scopes (#1069). Whether identity-provider tokens are scoped by a
    // claim table is a deployment decision with no per-request form, and the one identity-provider
    // context is the "no table" state every other identity-provider suite relies on; a table there
    // would leave their tokens reading nothing. IdpBearerMarketplaceScopeTests is the "table" state.
    private static final int BUDGET = 29;

    /** Where the measured breakdown is written, so a run's numbers survive for a PR body. */
    private static final Path REPORT = Path.of("target", "context-budget.txt");

    @Test
    void the_suite_builds_no_more_distinct_application_contexts_than_the_budget() throws IOException {
        SortedMap<String, String> contextsByKey = distinctContexts();
        writeReport(contextsByKey);

        assertThat(contextsByKey.size())
                .withFailMessage(
                        """
                        The test suite now builds %d distinct Spring application contexts; the budget is %d.

                        Each one is a live context held in Spring's test context cache (bounded to 8 in
                        pom.xml), so crossing the budget costs either heap or repeated context rebuilds.
                        Before raising BUDGET in %s, check whether the new property set could reuse an
                        existing posture, or whether the test needs a full context at all — see issue #305.

                        The property sets and the classes that declare them are in %s.

                        Current sets:
                        %s
                        """,
                        contextsByKey.size(),
                        BUDGET,
                        ContextBudgetTests.class.getSimpleName(),
                        REPORT,
                        contextsByKey.values().stream().collect(Collectors.joining("\n")))
                .isLessThanOrEqualTo(BUDGET);
    }

    /**
     * Every distinct context cache key the suite will ask for, keyed by a stable rendering of the
     * key so the report is diffable between runs.
     */
    private static SortedMap<String, String> distinctContexts() {
        Map<MergedContextConfiguration, StringBuilder> classesByConfiguration = new LinkedHashMap<>();
        ReflectionSupport.findAllClassesInPackage("dev.skillsgateway", ContextBudgetTests::startsAContext, name -> true)
                .forEach(testClass -> classesByConfiguration
                        .computeIfAbsent(
                                BootstrapUtils.resolveTestContextBootstrapper(testClass)
                                        .buildMergedContextConfiguration(),
                                configuration -> new StringBuilder())
                        .append(testClass.getSimpleName())
                        .append(' '));

        SortedMap<String, String> report = new TreeMap<>();
        // Keyed by the rendering and the classes together: two cache keys that differ only in what the
        // rendering leaves out (a @DynamicPropertySource) render alike, and must still count twice.
        classesByConfiguration.forEach((configuration, classes) -> {
            String entry =
                    render(configuration) + "\n      " + classes.toString().trim();
            report.put(entry, entry);
        });
        return report;
    }

    /**
     * The parts of the cache key a reader can act on: the properties and profiles a test declares.
     * The loader and the customizers are identical across this suite, so printing them would only
     * add noise.
     */
    private static String render(MergedContextConfiguration configuration) {
        String properties = String.join(", ", configuration.getPropertySourceProperties());
        String profiles = String.join(",", configuration.getActiveProfiles());
        return "  [" + (profiles.isEmpty() ? "no profiles" : profiles) + "] "
                + (properties.isEmpty() ? "(base context, no declared properties)" : properties);
    }

    private static boolean startsAContext(Class<?> candidate) {
        return !candidate.isInterface()
                && !java.lang.reflect.Modifier.isAbstract(candidate.getModifiers())
                && MergedAnnotations.from(candidate, SearchStrategy.TYPE_HIERARCHY)
                        .isPresent(SpringBootTest.class);
    }

    private static void writeReport(SortedMap<String, String> contextsByKey) throws IOException {
        Files.createDirectories(REPORT.getParent());
        Files.writeString(
                REPORT,
                "distinct application contexts: " + contextsByKey.size() + "\n\n"
                        + String.join("\n", contextsByKey.values()) + "\n");
    }
}
