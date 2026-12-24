package dev.skillsgateway.server.estate;

import dev.skillsgateway.server.admin.AdminAuditLogger;
import dev.skillsgateway.server.admin.MarketplaceRegistrationService;
import dev.skillsgateway.server.admin.RemovedHosting;
import dev.skillsgateway.server.approval.AutoApprovalService;
import dev.skillsgateway.server.approval.AutoApprovalSettingService;
import dev.skillsgateway.server.approval.AutoApprovalSettingService.SettingRequest;
import dev.skillsgateway.server.approval.AutoApprovalSettingValidationException;
import dev.skillsgateway.server.approval.NotInternalException;
import dev.skillsgateway.server.audit.AuditExportService;
import dev.skillsgateway.server.config.SkillsGatewayProperties.DeclaredAuditSink;
import dev.skillsgateway.server.config.SkillsGatewayProperties.DeclaredAutoApproval;
import dev.skillsgateway.server.config.SkillsGatewayProperties.DeclaredGrant;
import dev.skillsgateway.server.config.SkillsGatewayProperties.DeclaredMarketplace;
import dev.skillsgateway.server.config.SkillsGatewayProperties.DeclaredMcp;
import dev.skillsgateway.server.config.SkillsGatewayProperties.DeclaredPolicyRule;
import dev.skillsgateway.server.config.SkillsGatewayProperties.DeclaredWebhook;
import dev.skillsgateway.server.config.SkillsGatewayProperties.Estate;
import dev.skillsgateway.server.estate.EstateReconciliation.Entry;
import dev.skillsgateway.server.mcp.McpSetting;
import dev.skillsgateway.server.mcp.McpSettingSource;
import dev.skillsgateway.server.mcp.McpSettingsService;
import dev.skillsgateway.server.persistence.AuditSink;
import dev.skillsgateway.server.persistence.Marketplace;
import dev.skillsgateway.server.persistence.MarketplaceRepository;
import dev.skillsgateway.server.persistence.WebhookSubscriber;
import dev.skillsgateway.server.persistence.WebhookSubscriberRepository;
import dev.skillsgateway.server.policy.PolicyRule;
import dev.skillsgateway.server.policy.PolicyRuleService;
import dev.skillsgateway.server.roles.RolePrincipals;
import dev.skillsgateway.server.roles.RoleService;
import dev.skillsgateway.server.sync.SyncService;
import dev.skillsgateway.server.webhook.WebhookService;
import io.github.reqstool.annotations.Requirements;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Converges the running estate to the declared one (GW_ESTATE_0001–GW_ESTATE_0005): additively — an object
 * absent from the declaration is never deleted, deregistered or revoked — and idempotently — a
 * converged estate reconciles with zero writes and zero ledger entries. Every applied change goes
 * through the same validated, audited service path as its API equivalent, attributed to
 * {@link #ACTOR} so ledger consumers can tell declarative from interactive changes.
 */
@Service
public class EstateReconciler {

    private static final Logger log = LoggerFactory.getLogger(EstateReconciler.class);

    /** The reconciler's ledger identity: how declarative changes are told from interactive ones. */
    public static final String ACTOR = "config-reconciler";

    /** Sync modes a declaration may set; webhook mode's show-once HMAC secret is API-only (GW_ESTATE_0002). */
    private static final Set<String> DECLARABLE_SYNC_MODES =
            Set.of(Marketplace.SYNC_ON_DEMAND, Marketplace.SYNC_SCHEDULED);

    /** Below this, an operator-supplied HMAC key is a typo, not a secret (GW_ESTATE_0004). */
    private static final int MIN_SECRET_LENGTH = 16;

    /** Failure entries are not tied to a marketplace; the ledger column is NOT NULL. */
    private static final String NO_MARKETPLACE = "-";

    private final MarketplaceRegistrationService registrationService;
    private final MarketplaceRepository marketplaceRepository;
    private final SyncService syncService;
    private final RoleService roleService;
    private final WebhookService webhookService;
    private final WebhookSubscriberRepository subscriberRepository;
    private final AuditExportService auditExportService;
    private final PolicyRuleService policyRuleService;
    private final AdminAuditLogger auditLogger;
    private final AutoApprovalSettingService settingService;
    private final AutoApprovalService autoApprovalService;
    private final McpSettingsService mcpSettingsService;
    private final AtomicReference<EstateReconciliation> lastRun = new AtomicReference<>();

    public EstateReconciler(
            MarketplaceRegistrationService registrationService,
            MarketplaceRepository marketplaceRepository,
            SyncService syncService,
            RoleService roleService,
            WebhookService webhookService,
            WebhookSubscriberRepository subscriberRepository,
            AuditExportService auditExportService,
            PolicyRuleService policyRuleService,
            AdminAuditLogger auditLogger,
            AutoApprovalSettingService settingService,
            AutoApprovalService autoApprovalService,
            McpSettingsService mcpSettingsService) {
        this.mcpSettingsService = mcpSettingsService;
        this.settingService = settingService;
        this.autoApprovalService = autoApprovalService;
        this.registrationService = registrationService;
        this.marketplaceRepository = marketplaceRepository;
        this.syncService = syncService;
        this.roleService = roleService;
        this.webhookService = webhookService;
        this.subscriberRepository = subscriberRepository;
        this.auditExportService = auditExportService;
        this.policyRuleService = policyRuleService;
        this.auditLogger = auditLogger;
    }

    /**
     * One reconciliation pass: marketplaces, then grants (so a grant may reference a marketplace
     * declared in the same configuration), then webhook subscribers, then audit sinks.
     * Synchronized so startup and the on-demand endpoint can never interleave; the database's
     * unique constraints backstop any other writer. Entry validation failures are isolated and
     * reported (GW_ESTATE_0005); infrastructure failures propagate — a broken declaration must not brick
     * the gateway, but a broken database must not be papered over.
     */
    @Requirements({"GW_ESTATE_0001", "GW_ESTATE_0005"})
    public synchronized EstateReconciliation reconcile(Estate estate, String trigger) {
        List<Entry> entries = new ArrayList<>();
        // Defaults first, so a marketplace pin is decided against the defaults the estate declares.
        if (estate.mcp() != null && !estate.mcp().isEmpty()) {
            entries.add(isolated("mcp", "global-defaults", () -> reconcileMcpDefaults(estate.mcp())));
        }
        // Before marketplaces, so no approval a declaration sets off runs without the declared rules.
        for (DeclaredPolicyRule declared : estate.policyRules()) {
            entries.add(isolated("policy-rule", declared.name(), () -> reconcilePolicyRule(declared)));
        }
        for (DeclaredMarketplace declared : estate.marketplaces()) {
            entries.add(isolated("marketplace", declared.name(), () -> reconcileMarketplace(declared)));
        }
        for (DeclaredGrant declared : estate.grants()) {
            String name = grantName(declared);
            entries.add(isolated("grant", name, () -> reconcileGrant(declared)));
        }
        for (DeclaredWebhook declared : estate.webhooks()) {
            entries.add(isolated("webhook", declared.name(), () -> reconcileWebhook(declared)));
        }
        for (DeclaredAuditSink declared : estate.auditSinks()) {
            entries.add(isolated("audit-sink", declared.name(), () -> reconcileSink(declared)));
        }
        EstateReconciliation run = EstateReconciliation.of(trigger, entries);
        lastRun.set(run);
        if (run.failed() > 0) {
            log.error(
                    "estate reconciliation ({}): {} created, {} updated, {} unchanged, {} FAILED",
                    trigger,
                    run.created(),
                    run.updated(),
                    run.unchanged(),
                    run.failed());
        } else if (run.created() + run.updated() > 0) {
            log.info(
                    "estate reconciliation ({}): {} created, {} updated, {} unchanged",
                    trigger,
                    run.created(),
                    run.updated(),
                    run.unchanged());
        }
        return run;
    }

    /** The most recent run, startup included; empty only before the first run ever completes. */
    public Optional<EstateReconciliation> lastRun() {
        return Optional.ofNullable(lastRun.get());
    }

    /**
     * Runs one entry, isolating validation failures: the entry fails loudly — ERROR log and a
     * ledger record per run, because an unconvergeable declaration is drift an operator must see —
     * while the rest of the declaration still converges. Only {@link ResponseStatusException}
     * (what every shared validation path throws) is a validation failure; anything else is
     * infrastructure and propagates.
     */
    @Requirements({"GW_ESTATE_0005"})
    private Entry isolated(String kind, String name, EntryReconciliation reconciliation) {
        try {
            return reconciliation.run();
        } catch (ResponseStatusException e) {
            String reason = Objects.toString(e.getReason(), e.getMessage());
            log.error("estate reconciliation: {} '{}' failed: {}", kind, name, reason);
            auditLogger.record(
                    ACTOR,
                    NO_MARKETPLACE,
                    "estate-reconciliation-failed",
                    null,
                    "kind=%s name=%s reason=%s".formatted(kind, name, reason));
            return Entry.failed(kind, name, reason);
        }
    }

    /**
     * A declared marketplace enters through the exact registration gate the API uses (GW_ESTATE_0002):
     * name rules, reserved catalog name, URL scheme allowlist. The declaration has no ref field,
     * so the gateway-pinned ref (GW_INGEST_0006) cannot be overridden; a stored URL that differs from the
     * declared one is changed exactly where the API may change it, before the first snapshot
     * (GW_INGEST_0066), and is a failure everywhere else.
     */
    @Requirements({"GW_ESTATE_0002", "GW_INGEST_0041", "GW_INGEST_0066", "GW_AUTH_0090"})
    private Entry reconcileMarketplace(DeclaredMarketplace declared) {
        // An existing marketplace's MCP settings go first: a refusal below must not leave it under
        // global defaults this run has just widened, on this run or any rerun of it.
        Optional<String> mcp = marketplaceRepository.findByName(declared.name()).isPresent()
                ? reconcileMcp(declared.name(), declared.mcp())
                : Optional.empty();
        requireNoRemovedHosting(declared);
        String mode = declared.syncMode();
        if (mode != null && !DECLARABLE_SYNC_MODES.contains(mode)) {
            throw validationFailure("sync-mode must be one of %s; webhook mode's inbound secret is"
                    + " generated and shown once, so it cannot be declared".formatted(DECLARABLE_SYNC_MODES));
        }
        Optional<SettingRequest> autoApproval = autoApprovalOf(declared.autoApproval());
        Optional<Marketplace> existing = marketplaceRepository.findByName(declared.name());
        if (existing.isEmpty()) {
            autoApproval.ifPresent(request -> asEntryFailure(() -> settingService.checkRegistration(
                    declared.name(), declared.url(), request.enabled(), request.reason(), request.expiresAt())));
            // Reported, never refused (GW_INGEST_0041): the entry converges and says why its upstream
            // could not be read; the registration service has put the same on the ledger.
            List<String> warnings = new ArrayList<>(registrationService
                    .register(
                            declared.name(), declared.url(), ACTOR, MarketplaceRegistrationService.Reachability.REPORT)
                    .warnings());
            if (mode != null && !Marketplace.SYNC_ON_DEMAND.equals(mode)) {
                syncService.changeMode(declared.name(), mode, ACTOR);
            }
            autoApproval
                    .flatMap(request -> reconcileAutoApproval(declared.name(), request))
                    .ifPresent(warnings::add);
            reconcileMcp(declared.name(), declared.mcp()).ifPresent(warnings::add);
            return Entry.created(
                    "marketplace", declared.name(), warnings.isEmpty() ? null : String.join("; ", warnings));
        }
        Marketplace stored = existing.get();
        List<String> changes = new ArrayList<>();
        // An off switch goes first, so a refusal below does not leave automatic approval on.
        autoApproval
                .filter(request -> Boolean.FALSE.equals(request.enabled()))
                .flatMap(request -> reconcileAutoApproval(declared.name(), request))
                .ifPresent(changes::add);
        // Through the API's URL correction (GW_INGEST_0066), whose refusals are this entry's failure:
        // a marketplace with a snapshot, and a declared null URL.
        if (!Objects.equals(stored.url(), declared.url())) {
            changes.add("url=" + declared.url());
            changes.addAll(registrationService
                    .changeUrl(
                            declared.name(), declared.url(), ACTOR, MarketplaceRegistrationService.Reachability.REPORT)
                    .warnings());
        }
        if (mode != null && !mode.equals(stored.syncMode())) {
            syncService.changeMode(declared.name(), mode, ACTOR);
            changes.add("sync-mode=" + mode);
        }
        autoApproval
                .flatMap(request -> reconcileAutoApproval(declared.name(), request))
                .ifPresent(changes::add);
        mcp.ifPresent(changes::add);
        return changes.isEmpty()
                ? Entry.unchanged("marketplace", declared.name())
                : Entry.updated("marketplace", declared.name(), String.join("; ", changes));
    }

    /**
     * The hosted origin and the push policy were removed (GW_AUTH_0090). The declaration keeps both keys
     * so that an estate file that still sets them fails its entry in words, instead of binding as an
     * ignored key and turning into a confusing missing-URL failure. {@code origin: upstream}, which
     * was always the default, is still accepted.
     */
    private static void requireNoRemovedHosting(DeclaredMarketplace declared) {
        if (declared.origin() != null && !declared.origin().isBlank() && !"upstream".equals(declared.origin())) {
            throw validationFailure(RemovedHosting.message("the origin '" + declared.origin() + "'"));
        }
        if (declared.pushPolicy() != null && !declared.pushPolicy().isBlank()) {
            throw validationFailure(RemovedHosting.message("a push policy"));
        }
    }

    /**
     * Declared automatic approval as the request the API takes (GW_ESTATE_0006). An exemption is
     * refused, not dropped: it is a dated judgement by a named administrator, never configuration.
     */
    @Requirements({"GW_ESTATE_0006"})
    private static Optional<SettingRequest> autoApprovalOf(DeclaredAutoApproval declared) {
        if (declared == null) {
            return Optional.empty();
        }
        if (declared.exemption() != null && !declared.exemption().isEmpty()) {
            throw validationFailure("an exemption cannot be declared: it is a dated judgement by a named"
                    + " administrator, made with PUT /api/v1/marketplaces/{name}/auto-approval or in the portal");
        }
        if (declared.enabled() == null) {
            throw validationFailure("auto-approval.enabled must be true or false");
        }
        return Optional.of(new SettingRequest(declared.enabled(), declared.reason(), declared.expiresAt(), null));
    }

    /**
     * Applies declared automatic approval through the API's path, as {@link #ACTOR}, unless the
     * stored setting is already it. A declared expiry that has passed is converged too, so automatic
     * approval reads as off until the declaration changes rather than failing every run
     * (GW_ESTATE_0006).
     *
     * @return what changed, or empty when converged
     */
    @Requirements({"GW_ESTATE_0006"})
    private Optional<String> reconcileAutoApproval(String name, SettingRequest declared) {
        AutoApprovalSettingService.SettingView stored = settingService.view(name);
        boolean converged = stored.enabled() == declared.enabled()
                && (!declared.enabled()
                        || (declared.reason() != null
                                && declared.reason().trim().equals(stored.reason())
                                && declared.expiresAt() != null
                                && declared.expiresAt()
                                        .truncatedTo(ChronoUnit.MICROS)
                                        .equals(stored.expiresAt())));
        if (converged) {
            return Optional.empty();
        }
        // A withdrawal turned it off: a restart must not undo that (GW_APPROVAL_0048).
        if (declared.enabled()
                && !stored.enabled()
                && stored.reason() != null
                && stored.reason().startsWith("withdrawn: ")) {
            throw validationFailure(("automatic approval of '%s' was turned off by a withdrawal; an administrator"
                            + " turns it on again through the API")
                    .formatted(name));
        }
        asEntryFailure(() -> settingService.setDeclared(name, declared));
        if (declared.enabled()) {
            autoApprovalService.attemptNewest(name, "auto-approval-declared");
        }
        return Optional.of("auto-approval.enabled=" + declared.enabled());
    }

    /**
     * Applies a marketplace's declared MCP settings through the service the API uses, as {@link #ACTOR}.
     * A declared value is always held as the marketplace's own override, written whenever the setting
     * does not already resolve from such an override to that value, so a later change to the global
     * default cannot move it. An undeclared (null) value is never touched, and there is no clear: the
     * estate does not prune (GW_ESTATE_0007).
     *
     * @return what changed, or empty when converged
     */
    @Requirements({"GW_ESTATE_0007"})
    private Optional<String> reconcileMcp(String name, DeclaredMcp declared) {
        if (declared == null) {
            return Optional.empty();
        }
        Marketplace marketplace = marketplaceRepository
                .findByName(name)
                .orElseThrow(() -> validationFailure("marketplace '%s' is not registered".formatted(name)));
        McpSettingsService.Resolved stored = mcpSettingsService.resolve(marketplace.id());
        return applyMcp(declared, stored, name);
    }

    /** The two global defaults, reconciled once per run (GW_ESTATE_0007). */
    @Requirements({"GW_ESTATE_0007"})
    private Entry reconcileMcpDefaults(DeclaredMcp declared) {
        Optional<String> changes = applyMcp(declared, mcpSettingsService.resolveDefaults(), null);
        return changes.map(c -> Entry.updated("mcp", "global-defaults", c))
                .orElseGet(() -> Entry.unchanged("mcp", "global-defaults"));
    }

    private Optional<String> applyMcp(DeclaredMcp declared, McpSettingsService.Resolved stored, String marketplace) {
        List<String> changes = new ArrayList<>();
        if (needsWrite(declared.endpoint(), stored.endpoint(), marketplace)) {
            mcpSettingsService.set(McpSetting.ENDPOINT, declared.endpoint(), marketplace, null, ACTOR, null);
            changes.add("mcp.endpoint=" + declared.endpoint());
        }
        if (needsWrite(declared.global(), stored.global(), marketplace)) {
            mcpSettingsService.set(McpSetting.GLOBAL, declared.global(), marketplace, null, ACTOR, null);
            changes.add("mcp.global=" + declared.global());
        }
        return changes.isEmpty() ? Optional.empty() : Optional.of(String.join("; ", changes));
    }

    /**
     * A declared value is held as a stored setting of its own scope even when it equals what the scope
     * resolves to now: a marketplace's as its override, so a later change to the global default cannot
     * move it (GW_FACADE_0039), and a global default as a stored default, so it does not rest on the
     * built-in default, which a release can change.
     */
    private static boolean needsWrite(Boolean declared, McpSettingsService.Resolution stored, String marketplace) {
        if (declared == null) {
            return false;
        }
        McpSettingSource own = marketplace == null ? McpSettingSource.GLOBAL : McpSettingSource.MARKETPLACE;
        return stored.source() != own || stored.enabled() != declared;
    }

    /** The automatic-approval service's refusals are this entry's failure, as the API's are its 4xx. */
    private static void asEntryFailure(Runnable change) {
        try {
            change.run();
        } catch (AutoApprovalSettingValidationException | NotInternalException refused) {
            throw validationFailure(refused.getMessage());
        }
    }

    /**
     * A declared grant goes through the same validation and audited insert as the grants API
     * (GW_ESTATE_0003); an identical existing grant — declared or interactively created — is converged
     * state, so the reconciler checks before it writes and a duplicate is unchanged, not an error.
     */
    @Requirements({"GW_ESTATE_0003", "GW_AUTH_0060"})
    private Entry reconcileGrant(DeclaredGrant declared) {
        String name = grantName(declared);
        // Before the existence check, so a stored row carrying a malformed principal cannot make
        // the declaration read as converged.
        RolePrincipals.requireGrantable(declared.principal());
        boolean exists = roleService.rolesOf(declared.principal()).stream()
                .anyMatch(role -> Objects.equals(role.role(), declared.role())
                        && Objects.equals(role.marketplace(), declared.marketplace()));
        if (exists) {
            return Entry.unchanged("grant", name);
        }
        roleService.grant(declared.principal(), declared.role(), declared.marketplace(), ACTOR);
        return Entry.created("grant", name, null);
    }

    /** The entry's name; the principal escaped, because a malformed one lands on the ledger. */
    private static String grantName(DeclaredGrant declared) {
        return "%s/%s/%s"
                .formatted(
                        RolePrincipals.display(declared.principal()),
                        declared.role(),
                        Objects.toString(declared.marketplace(), "-"));
    }

    /**
     * A declared subscriber is created through the same path as the webhooks API, with the
     * operator-supplied secret in place of a generated one (GW_ESTATE_0004); an existing one converges
     * url, event filter and secret in place — rotation is a config edit away, audited without the
     * value. Update targets are re-validated against the same scheme allowlist as creation.
     */
    @Requirements({"GW_ESTATE_0004", "GW_WEBHOOK_0011"})
    private Entry reconcileWebhook(DeclaredWebhook declared) {
        requireUsableSecret(declared.secret());
        Optional<WebhookSubscriber> existing = webhookService.findSubscriber(declared.name());
        if (existing.isEmpty()) {
            webhookService.register(declared.name(), declared.url(), declared.events(), declared.secret(), ACTOR);
            return Entry.created("webhook", declared.name(), null);
        }
        WebhookSubscriber stored = existing.get();
        // A declared webhook named like a sink would otherwise rewrite the sink's channel (GW_WEBHOOK_0011).
        webhookService.requireNotSinkChannel(stored.id());
        List<String> events = WebhookService.normalizeEvents(declared.events());
        List<String> changes = new ArrayList<>();
        if (!stored.url().equals(declared.url())) {
            changes.add("url");
        }
        if (!stored.events().equals(events)) {
            changes.add("events");
        }
        if (!stored.secret().equals(declared.secret())) {
            changes.add("secret");
        }
        if (changes.isEmpty()) {
            return Entry.unchanged("webhook", declared.name());
        }
        webhookService.validateTarget(declared.url());
        subscriberRepository.update(stored.id(), declared.url(), declared.secret(), events);
        String detail = "changed=" + String.join(",", changes);
        auditLogger.record(ACTOR, NO_MARKETPLACE, "webhook-subscriber-updated", null, detail);
        return Entry.updated("webhook", declared.name(), detail);
    }

    /**
     * A declared sink is created through the same path as the audit API, with the operator's
     * secret (GW_ESTATE_0004). An existing one converges the target URL, the secret (via its delivery
     * channel, a webhook subscriber) and the batch size; {@code after} seeds the cursor at
     * creation only — the cursor is runtime progress, and re-applying it would re-deliver the
     * ledger on every deploy.
     */
    @Requirements({"GW_ESTATE_0004"})
    private Entry reconcileSink(DeclaredAuditSink declared) {
        requireUsableSecret(declared.secret());
        Optional<AuditSink> existing = auditExportService.findSinkByName(declared.name());
        if (existing.isEmpty()) {
            auditExportService.registerSink(
                    declared.name(), declared.url(), declared.after(), declared.batchSize(), declared.secret(), ACTOR);
            return Entry.created("audit-sink", declared.name(), null);
        }
        AuditSink stored = existing.get();
        WebhookSubscriber channel = subscriberRepository
                .findById(stored.subscriberId())
                .orElseThrow(() -> validationFailure("sink '%s' has no delivery channel".formatted(declared.name())));
        List<String> changes = new ArrayList<>();
        if (!channel.url().equals(declared.url())) {
            changes.add("url");
        }
        if (!channel.secret().equals(declared.secret())) {
            changes.add("secret");
        }
        boolean batchSizeChanged = declared.batchSize() != null && declared.batchSize() != stored.batchSize();
        if (batchSizeChanged) {
            changes.add("batch-size");
        }
        if (changes.isEmpty()) {
            return Entry.unchanged("audit-sink", declared.name());
        }
        if (changes.contains("url") || changes.contains("secret")) {
            webhookService.validateTarget(declared.url());
            subscriberRepository.update(channel.id(), declared.url(), declared.secret(), channel.events());
        }
        if (batchSizeChanged) {
            auditExportService.updateSinkBatchSize(stored.id(), declared.batchSize());
        }
        String detail = "changed=" + String.join(",", changes);
        auditLogger.record(ACTOR, NO_MARKETPLACE, "audit-sink-updated", null, detail);
        return Entry.updated("audit-sink", declared.name(), detail);
    }

    /**
     * A declared policy rule goes through the same compiled, audited lifecycle path as the policy
     * API (GW_APPROVAL_0006): an expression that does not compile to a boolean is an isolated entry
     * failure, an identical stored rule converges with zero writes, and drift in expression,
     * description or the enabled flag is an update through the service — never a direct write.
     */
    @Requirements({"GW_APPROVAL_0006"})
    private Entry reconcilePolicyRule(DeclaredPolicyRule declared) {
        boolean enabled = declared.enabled() == null || declared.enabled();
        Optional<PolicyRule> existing = policyRuleService.find(declared.name());
        if (existing.isEmpty()) {
            policyRuleService.create(declared.name(), declared.description(), declared.expression(), enabled, ACTOR);
            return Entry.created("policy-rule", declared.name(), null);
        }
        PolicyRule stored = existing.get();
        List<String> changes = new ArrayList<>();
        if (!Objects.equals(stored.expression(), declared.expression())) {
            changes.add("expression");
        }
        if (!Objects.equals(stored.description(), declared.description())) {
            changes.add("description");
        }
        if (stored.enabled() != enabled) {
            changes.add("enabled");
        }
        if (changes.isEmpty()) {
            return Entry.unchanged("policy-rule", declared.name());
        }
        policyRuleService.update(declared.name(), declared.description(), declared.expression(), enabled, ACTOR);
        return Entry.updated("policy-rule", declared.name(), "changed=" + String.join(",", changes));
    }

    /** A blank or trivially short HMAC key would silently weaken every signature (GW_ESTATE_0004). */
    @Requirements({"GW_ESTATE_0004"})
    private static void requireUsableSecret(String secret) {
        if (secret == null || secret.isBlank() || secret.length() < MIN_SECRET_LENGTH) {
            throw validationFailure("a declared secret must be at least %d characters; supply it by"
                    + " environment-variable reference, never inline".formatted(MIN_SECRET_LENGTH));
        }
    }

    /** Entry failures reuse the status type every shared validation path throws (see isolated). */
    private static ResponseStatusException validationFailure(String reason) {
        return new ResponseStatusException(org.springframework.http.HttpStatus.UNPROCESSABLE_CONTENT, reason);
    }

    @FunctionalInterface
    private interface EntryReconciliation {
        Entry run();
    }
}
