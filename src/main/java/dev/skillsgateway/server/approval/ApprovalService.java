package dev.skillsgateway.server.approval;

import dev.skillsgateway.server.admin.AdminAuditLogger;
import dev.skillsgateway.server.catalog.CatalogService;
import dev.skillsgateway.server.observability.GatewayMetrics;
import dev.skillsgateway.server.persistence.Marketplace;
import dev.skillsgateway.server.persistence.MarketplaceRemovedException;
import dev.skillsgateway.server.persistence.MarketplaceRepository;
import dev.skillsgateway.server.persistence.Snapshot;
import dev.skillsgateway.server.persistence.SnapshotClosureRepository;
import dev.skillsgateway.server.persistence.SnapshotNotFoundException;
import dev.skillsgateway.server.persistence.SnapshotRepository;
import dev.skillsgateway.server.policy.PolicyGate;
import dev.skillsgateway.server.storage.GitStorage;
import dev.skillsgateway.server.storage.ServedContentChangedEvent;
import dev.skillsgateway.server.vetting.ChainStaleness;
import dev.skillsgateway.server.vetting.VettingService;
import dev.skillsgateway.server.vetting.WaiverEvaluation;
import dev.skillsgateway.server.vetting.WaiverService;
import io.github.reqstool.annotations.Requirements;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ApprovalService {

    private static final Logger log = LoggerFactory.getLogger(ApprovalService.class);

    private final GitStorage storage;
    private final SnapshotRepository snapshotRepository;
    private final MarketplaceRepository marketplaceRepository;
    private final WaiverService waiverService;
    private final VettingService vettingService;
    private final PolicyGate policyGate;
    private final CatalogService catalogService;
    private final GatewayMetrics metrics;
    private final ReleaseAgeGate releaseAgeGate;
    private final FourEyesGate fourEyesGate;
    private final AdminAuditLogger auditLogger;
    private final VettingOverrideRepository vettingOverrideRepository;
    private final RevocationReversalRepository revocationReversalRepository;
    private final ClosureCompletenessGate closureGate;
    private final SnapshotClosureRepository closureRepository;
    private final ApplicationEventPublisher events;
    private final NameCollisionGate nameCollisionGate;
    private final PublicationLock publicationLock;

    @Autowired
    @Lazy
    private AutoApprovalSettingService autoApprovalSettings;

    public ApprovalService(
            GitStorage storage,
            SnapshotRepository snapshotRepository,
            MarketplaceRepository marketplaceRepository,
            WaiverService waiverService,
            VettingService vettingService,
            PolicyGate policyGate,
            CatalogService catalogService,
            GatewayMetrics metrics,
            ReleaseAgeGate releaseAgeGate,
            FourEyesGate fourEyesGate,
            AdminAuditLogger auditLogger,
            VettingOverrideRepository vettingOverrideRepository,
            RevocationReversalRepository revocationReversalRepository,
            ClosureCompletenessGate closureGate,
            SnapshotClosureRepository closureRepository,
            ApplicationEventPublisher events,
            NameCollisionGate nameCollisionGate,
            PublicationLock publicationLock) {
        this.storage = storage;
        this.snapshotRepository = snapshotRepository;
        this.marketplaceRepository = marketplaceRepository;
        this.waiverService = waiverService;
        this.vettingService = vettingService;
        this.policyGate = policyGate;
        this.catalogService = catalogService;
        this.metrics = metrics;
        this.releaseAgeGate = releaseAgeGate;
        this.fourEyesGate = fourEyesGate;
        this.auditLogger = auditLogger;
        this.vettingOverrideRepository = vettingOverrideRepository;
        this.revocationReversalRepository = revocationReversalRepository;
        this.closureGate = closureGate;
        this.closureRepository = closureRepository;
        this.events = events;
        this.nameCollisionGate = nameCollisionGate;
        this.publicationLock = publicationLock;
    }

    /** Ledger event for an approval refused because an administrator had withdrawn the commit. */
    public static final String EVENT_REFUSED_STANDING_REVOCATION = "approval-refused-withdrawn";

    /** Ledger event for an administrator reversing another administrator's withdrawal. */
    public static final String EVENT_REVOCATION_REVERSED = "snapshot-revocation-reversed";

    /** Ledger event for an approval the cooling-off window refused (GW_APPROVAL_0004.5). */
    static final String EVENT_REFUSED = "snapshot-approval-refused";

    /**
     * Ledger event for an administrator approving a snapshot over a blocked vetting outcome
     * (GW_VETTING_0028) — deliberately its own event so an override is never indistinguishable from a clean
     * approval on the ledger.
     */
    public static final String EVENT_OVERRIDE = "snapshot-approved-over-vetting-failure";

    /**
     * An approval decided on evidence a superseded chain produced (GW_VETTING_0038.1). Written beside the
     * approval, never instead of it, and never as a refusal: the gateway states the fact and the
     * reviewer owns the decision, exactly as it does for an override and a waiver.
     */
    public static final String EVENT_APPROVED_ON_SUPERSEDED_CHAIN = "snapshot-approved-on-superseded-chain";

    /**
     * An administrator's request to approve past a blocked vetting outcome (GW_VETTING_0028). The captain
     * disconnecting the autopilot: it lifts only the vetting gate, requires a reason, and is
     * admin-only (enforced at the controller). {@link #none()} is the ordinary approval, which
     * overrides nothing.
     */
    public record ApprovalOverride(boolean vettingFailure, boolean revocationReversal, String reason) {

        private static final ApprovalOverride NONE = new ApprovalOverride(false, false, null);

        public static ApprovalOverride none() {
            return NONE;
        }

        public static ApprovalOverride ofVettingFailure(String reason) {
            return new ApprovalOverride(true, false, reason);
        }

        /**
         * An administrator reversing another administrator's withdrawal (GW_APPROVAL_0017). A second
         * kind on this field rather than an endpoint of its own: reversing is not an act, it is an
         * approval that acknowledges what it is undoing, and a second write path into the served
         * set is the thing worth avoiding.
         */
        public static ApprovalOverride ofRevocationReversal(String reason) {
            return new ApprovalOverride(false, true, reason);
        }

        public boolean hasReason() {
            return reason != null && !reason.isBlank();
        }
    }

    /**
     * An approved snapshot, the waivers that were in force when the gate let it through — empty for
     * a snapshot the chain cleared on its own merits (GW_VETTING_0011) — and how long ago the gateway first
     * ingested its commit, which the ledger records against the decision (GW_APPROVAL_0004.5).
     */
    public record Approved(
            Snapshot snapshot,
            List<WaiverEvaluation.Suppression> waiversApplied,
            Duration ingestionAge,
            List<FourEyesConflictException.Conflict> fourEyesConflicts,

            /** The administrator's override of a blocked vetting outcome, or null (GW_VETTING_0028). */
            VettingOverrideRecord vettingOverride,

            /** The reversal of an administrator's withdrawal, or null (GW_APPROVAL_0017). */
            RevocationReversalRecord revocationReversal,

            /**
             * Whether the evidence this approval relied on came from the chain in force at the moment it
             * was decided (GW_VETTING_0038.1). Captured here rather than read back afterwards: a reviewer can
             * leave a page open, and the ledger has to record the chain in force when the decision
             * landed.
             */
            ChainStaleness chainStaleness) {

        public Approved {
            fourEyesConflicts = fourEyesConflicts == null ? List.of() : List.copyOf(fourEyesConflicts);
        }
    }

    /**
     * Records the decision, then copies the pinned commit to published and advances main.
     *
     * <p>The vetting gate comes first and fails closed (GW_APPROVAL_0003): a snapshot whose <em>effective</em>
     * outcome is blocked — its latest chain run objects and at least one blocking finding is not
     * covered by an active waiver, including the case of a snapshot with no chain run at all — is
     * refused. The check precedes the state transition, so a refused approval leaves the snapshot
     * held and publishes nothing.
     *
     * <p>A reviewer has no override. Approving past objecting vetters means recording a scoped,
     * expiring waiver for each blocking finding first, so the reviewer accepts exactly what was
     * found and nothing else. The waivers that were in force are returned to the caller, which
     * appends them to the ledger as the acting identity. An administrator's override of a blocked
     * outcome (GW_VETTING_0028) is a separate, audited act, not a reviewer's to make.
     *
     * <p>A snapshot that re-vetting revoked (GW_VETTING_0013) comes back through this exact method and no
     * other. That is what "not re-publishable without a fresh approve decision" means concretely:
     * the same gate, evaluated against the same effective outcome — so the violation that caused
     * the revocation must have been waived, or fixed by re-ingestion, before this can succeed — and
     * a new reviewer identity and timestamp recorded by the transition. There is no un-revoke.
     *
     * <p>Last of the preconditions — after the vetting gate and the policy gate — is the cooling-off
     * window (GW_APPROVAL_0004): a snapshot whose commit the gateway first ingested less than the configured
     * minimum release age ago is refused, however clear its verdicts and rules are. It goes last
     * deliberately. All three refusals are disqualifying, but the other two tell a reviewer about
     * something to do — waive these findings, or take that rule up with whoever owns it — while
     * this one only says how long to wait, and reporting the actionable ones first is what lets
     * that work happen <em>during</em> the window rather than after it. Rejection is not gated at
     * all: refusing to let a reviewer say no to suspicious content quickly would invert the purpose
     * of the window.
     *
     * @return the decided snapshot together with the waivers that let it through
     */
    @Requirements({"GW_APPROVAL_0002", "GW_APPROVAL_0003", "GW_VETTING_0013", "GW_APPROVAL_0004"})
    public Approved approve(long snapshotId, String reviewer) {
        return approve(snapshotId, reviewer, ApprovalOverride.none());
    }

    /**
     * As {@link #approve(long, String)}, but with an administrator's override of a blocked vetting
     * outcome (GW_VETTING_0028). When {@code override.vettingFailure()} is set and the effective outcome is
     * blocked, the vetting gate is lifted instead of refusing — the reason is required, the block
     * is recorded as a distinct ledger event and a standing marker on the snapshot, and every other
     * gate (policy, cooling-off, four-eyes) still runs. The admin-only nature of the override is
     * enforced by the caller; this method assumes an override request has already been authorized.
     */
    @Requirements({
        "GW_APPROVAL_0002",
        "GW_APPROVAL_0003",
        "GW_VETTING_0013",
        "GW_APPROVAL_0004",
        "GW_VETTING_0028",
        "GW_APPROVAL_0019",
        "GW_APPROVAL_0019.4"
    })
    public Approved approve(long snapshotId, String reviewer, ApprovalOverride override) {
        // Observation only (GW_OBSERVABILITY_0003): timing and outcome around the unchanged decision — a
        // vetting-blocked refusal is the observation's error and still propagates untouched.
        return metrics.observeApproval("approve", () -> doApprove(snapshotId, reviewer, override));
    }

    private Approved doApprove(long snapshotId, String reviewer, ApprovalOverride overrideRequest) {
        // The database cannot store it, and the override's record is written after publication (GW_APPROVAL_0048).
        requireStorable(overrideRequest.reason());
        // The state machine comes first: a snapshot that is neither held nor revoked is unapprovable
        // for a reason that has nothing to do with vetting, and saying "vetting blocked it" would
        // be wrong.
        Snapshot current =
                snapshotRepository.findById(snapshotId).orElseThrow(() -> new SnapshotNotFoundException(snapshotId));
        Marketplace marketplace = marketplaceRepository
                .findById(current.marketplaceId())
                .orElseThrow(
                        () -> new ApprovalException("marketplace %d not found".formatted(current.marketplaceId())));
        // Before any gate writes to the ledger (GW_INGEST_0034): a removed marketplace has nothing to
        // publish into. SnapshotRepository.decide re-checks under a lock, which is the guarantee.
        if (marketplaceRepository.removed(marketplace.id())) {
            throw new MarketplaceRemovedException(snapshotId);
        }
        List<WaiverEvaluation.Suppression> applied = List.of();
        List<FourEyesConflictException.Conflict> conflicts = List.of();
        Duration ingestionAge = Duration.ZERO;
        // Read at the decision, not carried from whatever surface displayed the evidence: a reviewer
        // can leave a page open, and the ledger has to name the chain in force when the decision
        // landed (GW_VETTING_0038.1). It gates nothing below — no branch reads it.
        ChainStaleness staleness = vettingService.chainStaleness(current);
        OverrideCapture override = null;
        ReversalCapture reversal = null;
        if (current.decidable()) {
            // Before every other gate (GW_APPROVAL_0013), and before the override below can lift anything:
            // a snapshot whose recorded closure does not describe the commit it pins is refused
            // whatever vetting, policy or a reviewer say about it. The override lifts the vetting
            // gate; it is not a decision to publish content whose provenance is unknown.
            requireCompleteClosure(current, marketplace, reviewer);
            // Then the withdrawal, before the gates that reason about content (GW_APPROVAL_0017).
            // An administrator withdrew this commit on knowledge the chain does not hold, so there
            // is no finding to waive and the chain will happily clear it — which is exactly why an
            // ordinary approval must refuse here rather than further down. Lifting it is the one
            // thing a waiver cannot do; only another administrator can, and never the one who
            // withdrew it.
            reversal = requireNoStandingRevocation(current, marketplace, overrideRequest, reviewer);
            WaiverEvaluation.Effect effect = waiverService.evaluate(current);
            if (effect.blocked()) {
                // No blanket override existed here by design; GW_VETTING_0028 adds one, and only for an
                // administrator who states a reason. When one is requested the vetting gate is
                // lifted — the block is recorded rather than refused — and every other gate below
                // still runs. Without a request the refusal is exactly as before.
                if (!overrideRequest.vettingFailure()) {
                    throw new VettingBlockedException(snapshotId, effect.blockingVetters(), effect.uncovered());
                }
                if (!overrideRequest.hasReason()) {
                    throw new MissingOverrideReasonException(snapshotId);
                }
                override = OverrideCapture.of(overrideRequest.reason(), effect);
            }
            applied = effect.suppressions();
            // The policy gate (GW_APPROVAL_0007) comes after vetting and before the state transition: every
            // enabled deny rule is evaluated over facts built at this instant, fail-closed — a rule
            // that matches, errors, or cannot see the facts refuses the approval, records the
            // decision on the ledger (GW_APPROVAL_0008), and leaves the snapshot held with nothing published.
            policyGate.enforce(current, marketplace, reviewer);
            // The estate question (GW_APPROVAL_0019), with the content questions and before the wait: it
            // is actionable — waive it or leave it held — and a waiver it relies on joins the others,
            // so the four-eyes rule below sees it (GW_APPROVAL_0020). The vetting override above does
            // not reach it. Re-evaluated authoritatively at the transition below.
            applied = concat(applied, requireNoNameCollision(current, marketplace, reviewer));
            ingestionAge = requireReleaseAge(current, marketplace, reviewer);
            // Separation of duties last, and after waiver evaluation (GW_APPROVAL_0010): the set of waivers
            // this approval leans on is only known once the effective outcome has been computed,
            // and one of them being the reviewer's own is a conflict. In enforce mode this throws
            // before the state transition below, so a refused approval leaves the snapshot held
            // with nothing published; in warn mode it returns what it found for the ledger.
            conflicts = requireFourEyes(current, marketplace, applied, reviewer);
        }
        if (!current.decidable()) {
            // Refused on the row the gates were skipped for (GW_APPROVAL_0031): deciding it would re-read a
            // state that may have changed since, and the gates above never judged that one.
            throw new IllegalStateException(
                    "invalid transition %s -> %s".formatted(current.state(), Snapshot.APPROVED));
        }
        try {
            // The object copy first, unlocked: it is the slow part and serves nothing.
            storage.stage(marketplace.name(), current.sha());
        } catch (IOException | RuntimeException stageFailed) {
            throw new ApprovalException("publish failed for snapshot %d".formatted(snapshotId), stageFailed);
        }
        AtomicReference<List<WaiverEvaluation.Suppression>> atDecision = new AtomicReference<>(applied);
        Snapshot decided;
        try {
            // Then the decision and the served references together, under the marketplace's
            // publication lock (GW_APPROVAL_0032): a withdrawal waits for both, or this waits for it and
            // the compare-and-set decision refuses. Publication is one seam operation
            // (GW_FACADE_0015), and a refusal rolls the decision back with it (GW_APPROVAL_0012).
            boolean overridden = override != null;
            List<WaiverEvaluation.Suppression> judged = applied;
            decided = publicationLock.holding(marketplace.id(), () -> {
                Snapshot transitioned = nameCollisionGate.guarded(current, () -> {
                    // Withdrawn while this approval waited: nothing is published automatically any more.
                    if (AutoApprovalService.ACTOR.equals(reviewer)
                            && autoApprovalSettings != null
                            && !autoApprovalSettings.enabled(marketplace.name())) {
                        throw new IllegalStateException(
                                "automatic approval was turned off for '%s'".formatted(marketplace.name()));
                    }
                    atDecision.set(requireStillClear(current, marketplace, reviewer, overridden, judged));
                    return snapshotRepository.decide(current, Snapshot.APPROVED, reviewer);
                });
                try {
                    storage.commitPublication(marketplace.name(), transitioned.sha());
                } catch (IOException | RuntimeException publishFailed) {
                    throw new PublicationRefused(publishFailed);
                }
                // Serving again is what lifts a withdrawal's serve-nothing choice (GW_APPROVAL_0033).
                marketplaceRepository.resumeServing(marketplace.id());
                return transitioned;
            });
        } catch (NameCollisionException | PluginInventoryUnavailableException refused) {
            recordNameCollisionRefusal(current, marketplace, reviewer, refused);
            throw refused;
        } catch (PublicationRefused refused) {
            throw new ApprovalException("publish failed for snapshot %d".formatted(snapshotId), refused.getCause());
        }
        applied = atDecision.get();
        String sha = decided.sha();
        // The override marker is written only once the publication has actually landed (GW_VETTING_0028):
        // the snapshot is now served over a vetting failure, so the standing marker that says so
        // must not exist for a snapshot that was never published. The ledger event is written by
        // the caller once approve returns, beside snapshot-approved, exactly as the four-eyes
        // warn-mode conflict is.
        // Written only once the publication has landed, for the reason the vetting-override marker
        // is: the snapshot is now served over a withdrawal somebody reversed, and a standing marker
        // saying so must not exist for a snapshot that was never published.
        RevocationReversalRecord reversalRecord = reversal == null
                ? null
                : revocationReversalRepository.record(
                        snapshotId,
                        reversal.revocationReason(),
                        reversal.revokedBy(),
                        reversal.revokedAt(),
                        reversal.reason(),
                        reviewer);
        if (reversalRecord != null) {
            auditLogger.record(
                    reviewer,
                    marketplace.name(),
                    EVENT_REVOCATION_REVERSED,
                    sha,
                    "reversed the withdrawal by %s (%s); reason: %s"
                            .formatted(reversal.revokedBy(), reversal.revocationReason(), reversal.reason()));
        }
        VettingOverrideRecord overrideRecord = override == null
                ? null
                : vettingOverrideRepository.record(
                        snapshotId,
                        override.reason(),
                        override.blockingVetters(),
                        override.uncoveredFindings(),
                        reviewer);
        // The published set just grew; the catalog re-derives from it (GW_FACADE_0004). Never fails the
        // approval that triggered it.
        catalogService.rebuildQuietly();
        // And it is announced, for whatever keeps a copy of what is served — today the read-only
        // forge mirror (GW_FACADE_0020). An event rather than a call because none of those consumers may
        // affect this decision (GW_FACADE_0021): the publication has already landed, and a listener that
        // fails leaves it landed.
        events.publishEvent(new ServedContentChangedEvent(marketplace.name(), "snapshot-approved"));
        return new Approved(decided, applied, ingestionAge, conflicts, overrideRecord, reversalRecord, staleness);
    }

    static void requireStorable(String reason) {
        if (reason != null && reason.indexOf(0) >= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "a reason may not contain a NUL character");
        }
    }

    /**
     * What was blocking at the moment an administrator overrode the vetting gate (GW_VETTING_0028),
     * rendered for the ledger, the standing marker, and the refusal-that-was-not. Captured from the
     * effective outcome before the state transition, so it names exactly what the administrator
     * took responsibility for.
     */
    private record OverrideCapture(String reason, List<String> blockingVetters, List<String> uncoveredFindings) {

        static OverrideCapture of(String reason, WaiverEvaluation.Effect effect) {
            List<String> vetters = effect.blockingVetters();
            List<String> findings = effect.uncovered().stream()
                    .map(WaiverEvaluation.UncoveredFinding::describe)
                    .toList();
            return new OverrideCapture(
                    reason, vetters.isEmpty() ? null : List.copyOf(vetters), findings.isEmpty() ? null : findings);
        }
    }

    /** The administrator's override of a blocked vetting outcome for this snapshot, or empty. */
    @Requirements({"GW_VETTING_0028"})
    public Optional<VettingOverrideRecord> vettingOverride(long snapshotId) {
        return vettingOverrideRepository.findBySnapshot(snapshotId);
    }

    /**
     * The cooling-off window (GW_APPROVAL_0004.3), with the refusal appended to the ledger before it
     * is raised (GW_APPROVAL_0004.5). A blocked approval that left no trace would make the control
     * unauditable: from the ledger alone one could not tell a window that was never tested from one
     * that turned an attempt away, which is precisely the event worth seeing twice in a row.
     *
     * @return how long ago the commit was first ingested, for the ledger entry of the decision
     */
    @Requirements({"GW_APPROVAL_0004.3", "GW_APPROVAL_0004.5"})
    private Duration requireReleaseAge(Snapshot snapshot, Marketplace marketplace, String reviewer) {
        try {
            return releaseAgeGate.require(snapshot);
        } catch (SnapshotTooYoungException tooYoung) {
            auditLogger.record(
                    reviewer,
                    marketplace.name(),
                    EVENT_REFUSED,
                    snapshot.sha(),
                    "minimum-release-age: age=%s, remaining=%s"
                            .formatted(
                                    ReleaseAgeGate.format(Duration.ofSeconds(
                                            tooYoung.eligibility().ageSeconds())),
                                    ReleaseAgeGate.format(Duration.ofSeconds(
                                            tooYoung.eligibility().remainingSeconds()))));
            throw tooYoung;
        }
    }

    /** What a reversal needs to remember until the publication it authorises has actually landed. */
    private record ReversalCapture(
            String revocationReason, String revokedBy, OffsetDateTime revokedAt, String reason) {}

    /**
     * The standing-withdrawal gate (GW_APPROVAL_0017): an ordinary approval of a commit an
     * administrator withdrew is refused, and lifting it takes a second administrator.
     *
     * <p>Scoped to the administrative kind alone. A re-vetting revocation is a chain verdict against
     * a finding, and it lifts by clearing that finding — a waiver, or an upstream fix the next run
     * sees — which is what GW_VETTING_0013 requires and nothing here changes.
     *
     * <p>The refusal names the withdrawal, its reason, who made it and when. That is not a
     * courtesy: a reviewer who meets an unexplained refusal reasonably suspects a defect and looks
     * for a way around it, while one who is told what was withdrawn and why has what they need to
     * judge whether anything has actually changed.
     *
     * <p>The second-identity check is deliberately not {@link FourEyesGate}. That gate compares the
     * reviewer against the registrant, the ingester and waiver authors — never the revoker — and
     * its default mode records a conflict and proceeds, which would make single-handed reversal the
     * default. Here it is unconditional, and the database carries the same constraint so no later
     * call site can lose it.
     *
     * @return what the reversal must record once publication lands, or null when there was no
     *     standing withdrawal to reverse
     */
    @Requirements({"GW_APPROVAL_0017"})
    private ReversalCapture requireNoStandingRevocation(
            Snapshot snapshot, Marketplace marketplace, ApprovalOverride overrideRequest, String reviewer) {
        Optional<Snapshot> withdrawn =
                snapshotRepository.administrativeRevocationOf(snapshot.marketplaceId(), snapshot.sha());
        if (withdrawn.isEmpty()) {
            if (overrideRequest.revocationReversal()) {
                throw new NothingToReverseException(snapshot.id());
            }
            return null;
        }
        Snapshot revocation = withdrawn.get();
        if (!overrideRequest.revocationReversal()) {
            auditLogger.record(
                    reviewer,
                    marketplace.name(),
                    EVENT_REFUSED_STANDING_REVOCATION,
                    snapshot.sha(),
                    "withdrawn by %s: %s".formatted(revocation.revokedBy(), revocation.violation()));
            throw new SnapshotWithdrawnException(
                    snapshot.id(), revocation.violation(), revocation.revokedBy(), revocation.revokedAt());
        }
        if (!overrideRequest.hasReason()) {
            throw new MissingReversalReasonException(snapshot.id());
        }
        if (reviewer.equals(revocation.revokedBy())) {
            throw new SelfReversalException(snapshot.id(), reviewer);
        }
        return new ReversalCapture(
                revocation.violation(),
                revocation.revokedBy(),
                revocation.revokedAt() == null ? null : revocation.revokedAt().atOffset(java.time.ZoneOffset.UTC),
                overrideRequest.reason());
    }

    /**
     * The closure-completeness gate (GW_APPROVAL_0013), with its refusal on the ledger before it is raised —
     * for the reason every refusing gate here records itself: a control that turns approvals away
     * silently cannot be audited, and this one firing at all means something other than the
     * gateway has been at the snapshot.
     */
    @Requirements({"GW_APPROVAL_0013"})
    private void requireCompleteClosure(Snapshot snapshot, Marketplace marketplace, String reviewer) {
        try {
            closureGate.require(snapshot, marketplace);
        } catch (ClosureIncompleteException refused) {
            auditLogger.record(
                    reviewer,
                    marketplace.name(),
                    EVENT_REFUSED,
                    snapshot.sha(),
                    "closure-incomplete: " + String.join("; ", refused.discrepancies()));
            throw refused;
        }
    }

    /**
     * The name-collision gate (GW_APPROVAL_0019), with its refusal on the ledger before it is raised
     * (GW_APPROVAL_0021).
     *
     * @return the waivers it relied on
     */
    @Requirements({"GW_APPROVAL_0019", "GW_APPROVAL_0020", "GW_APPROVAL_0021"})
    private List<WaiverEvaluation.Suppression> requireNoNameCollision(
            Snapshot snapshot, Marketplace marketplace, String reviewer) {
        try {
            return nameCollisionGate.require(snapshot, marketplace).suppressions();
        } catch (NameCollisionException | PluginInventoryUnavailableException refused) {
            recordNameCollisionRefusal(snapshot, marketplace, reviewer, refused);
            throw refused;
        }
    }

    /**
     * The transition, inside the transaction that re-asks the name-collision question under the
     * approvals' lock (GW_APPROVAL_0019.3). A refusal there is ledgered here, after the rollback, so the
     * entry is not rolled back with it.
     */
    @Requirements({"GW_APPROVAL_0019.3", "GW_APPROVAL_0021"})
    /** A publication that did not take effect inside the lock; unwrapped by the caller. */
    private static final class PublicationRefused extends RuntimeException {
        PublicationRefused(Throwable cause) {
            super(cause);
        }
    }

    private void recordNameCollisionRefusal(
            Snapshot snapshot, Marketplace marketplace, String reviewer, RuntimeException refused) {
        String detail = refused instanceof NameCollisionException collision
                ? NameCollisionGate.RULE_ID + ": " + NameCollisionException.describe(collision.collisions())
                : "plugin-inventory-unavailable: the plugin names could not be read";
        auditLogger.record(reviewer, marketplace.name(), EVENT_REFUSED, snapshot.sha(), detail);
    }

    private static List<WaiverEvaluation.Suppression> concat(
            List<WaiverEvaluation.Suppression> first, List<WaiverEvaluation.Suppression> second) {
        if (second.isEmpty()) {
            return first;
        }
        List<WaiverEvaluation.Suppression> all = new java.util.ArrayList<>(first);
        all.addAll(second);
        return List.copyOf(all);
    }

    /**
     * What the name-collision rule would say about approving this snapshot now, deciding nothing
     * (GW_APPROVAL_0021): the same evaluation an approval runs.
     */
    @Requirements({"GW_APPROVAL_0021"})
    public Optional<NameCollisionGate.Check> nameCollisions(long snapshotId) {
        return snapshotRepository
                .findById(snapshotId)
                .map(snapshot -> nameCollisionGate.evaluate(
                        snapshot,
                        marketplaceRepository
                                .findById(snapshot.marketplaceId())
                                .orElseThrow(() -> new ApprovalException(
                                        "marketplace %d not found".formatted(snapshot.marketplaceId())))));
    }

    /**
     * The four-eyes gate, with a refusal appended to the ledger before it is raised - for the same
     * reason the cooling-off refusal is: a control that turns approvals away invisibly cannot be
     * audited, and a refused self-approval is the one event an operator most needs to see.
     */
    @Requirements({"GW_APPROVAL_0010", "GW_APPROVAL_0011"})
    private List<FourEyesConflictException.Conflict> requireFourEyes(
            Snapshot snapshot, Marketplace marketplace, List<WaiverEvaluation.Suppression> applied, String reviewer) {
        try {
            return fourEyesGate.require(snapshot, marketplace, applied, reviewer);
        } catch (FourEyesConflictException refused) {
            auditLogger.record(
                    reviewer,
                    marketplace.name(),
                    FourEyesGate.EVENT_CONFLICT,
                    snapshot.sha(),
                    "mode=ENFORCE, refused, conflicts=" + FourEyesGate.describe(refused.conflicts()));
            throw refused;
        }
    }

    /** A waiver may be revoked, expire or appear while the approval waits for the lock. */
    private List<WaiverEvaluation.Suppression> requireStillClear(
            Snapshot current,
            Marketplace marketplace,
            String reviewer,
            boolean overridden,
            List<WaiverEvaluation.Suppression> judged) {
        WaiverEvaluation.Effect effect = waiverService.evaluate(current);
        if (effect.blocked() && !overridden) {
            throw new VettingBlockedException(current.id(), effect.blockingVetters(), effect.uncovered());
        }
        List<WaiverEvaluation.Suppression> now =
                concat(effect.suppressions(), requireNoNameCollision(current, marketplace, reviewer));
        if (!judged.containsAll(now)) {
            requireFourEyes(current, marketplace, now, reviewer);
        }
        return now;
    }

    /**
     * What the four-eyes rule would say about this reviewer and this snapshot, without deciding
     * anything (GW_APPROVAL_0010). Evaluates the waivers exactly as an approval would, so the answer names
     * the waiver conflicts a real approval would raise rather than an approximation of them.
     */
    @Requirements({"GW_APPROVAL_0010"})
    public Optional<FourEyesGate.FourEyesCheck> fourEyes(long snapshotId, String reviewer) {
        return snapshotRepository.findById(snapshotId).map(snapshot -> {
            Marketplace marketplace =
                    marketplaceRepository.findById(snapshot.marketplaceId()).orElse(null);
            List<WaiverEvaluation.Suppression> applied = snapshot.decidable() && marketplace != null
                    ? concat(
                            waiverService.evaluate(snapshot).suppressions(),
                            nameCollisionGate.evaluate(snapshot, marketplace).suppressions())
                    : List.of();
            List<FourEyesConflictException.Conflict> conflicts =
                    fourEyesGate.conflicts(snapshot, marketplace, applied, reviewer);
            return new FourEyesGate.FourEyesCheck(
                    fourEyesGate.mode(), conflicts, !conflicts.isEmpty() && fourEyesGate.enforcing());
        });
    }

    /** Whether the snapshot has cleared the cooling-off window, and when it will if it has not. */
    @Requirements({"GW_APPROVAL_0004.4"})
    public Optional<ReleaseAgeGate.Eligibility> releaseAge(long snapshotId) {
        return snapshotRepository.findById(snapshotId).map(releaseAgeGate::evaluate);
    }

    public Snapshot reject(long snapshotId, String reviewer) {
        return metrics.observeApproval("reject", () -> {
            Snapshot current = snapshotRepository
                    .findById(snapshotId)
                    .orElseThrow(() -> new SnapshotNotFoundException(snapshotId));
            return snapshotRepository.decide(current, Snapshot.REJECTED, reviewer);
        });
    }

    @Requirements({"GW_INGEST_0004", "GW_INGEST_0030.5"})
    public Optional<Provenance> provenance(long snapshotId) {
        return snapshotRepository.findById(snapshotId).map(snapshot -> {
            Marketplace marketplace =
                    marketplaceRepository.findById(snapshot.marketplaceId()).orElse(null);
            return new Provenance(
                    snapshot.id(),
                    marketplace == null ? null : marketplace.name(),
                    marketplace == null ? null : marketplace.url(),
                    snapshot.upstreamSha(),
                    snapshot.sha(),
                    closureRepository.findBySnapshot(snapshot.id()).orElse(null),
                    snapshot.state(),
                    snapshot.violation(),
                    snapshot.createdAt(),
                    snapshot.decidedBy(),
                    snapshot.decidedAt(),
                    snapshot.revokedAt(),
                    snapshot.revokedBy());
        });
    }

    @Schema(description = "Provenance of a snapshot: what was served, from where, and who approved it")
    public record Provenance(
            long snapshotId,
            String marketplace,

            /** Null only when the marketplace record is no longer there to ask. */
            String upstreamUrl,

            @Schema(description = "The commit ingested from upstream")
            String upstreamSha,

            @Schema(
                    description = "The commit the snapshot pins and serves; differs from upstreamSha only for a"
                            + " composite with resolved external plugin sources")
            String sha,

            @Schema(description = "The resolved closure of external plugin sources, or null when there is none")
            SnapshotClosureRepository.Closure closure,

            String state,
            String violation,
            Instant ingestedAt,
            String decidedBy,
            Instant decidedAt,

            @Schema(description = "When re-vetting revoked the snapshot, or null")
            Instant revokedAt,

            @Schema(description = "Identity that revoked it, or null")
            String revokedBy) {}
}
