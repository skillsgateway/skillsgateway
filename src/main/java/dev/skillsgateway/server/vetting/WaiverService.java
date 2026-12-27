package dev.skillsgateway.server.vetting;

import dev.skillsgateway.server.admin.AdminAuditLogger;
import dev.skillsgateway.server.approval.NameCollisionGate;
import dev.skillsgateway.server.persistence.Marketplace;
import dev.skillsgateway.server.persistence.MarketplaceRepository;
import dev.skillsgateway.server.persistence.Snapshot;
import dev.skillsgateway.server.persistence.SnapshotNotFoundException;
import dev.skillsgateway.server.persistence.SnapshotRepository;
import dev.skillsgateway.server.policy.SnapshotFactsRepository;
import io.github.reqstool.annotations.Requirements;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Waivers: creation with the fields that make an acceptance reviewable, revocation, and the
 * effective-outcome evaluation the approval gate and the reviewer surface both read (GW_VETTING_0007,
 * GW_VETTING_0008, GW_VETTING_0009, GW_VETTING_0011).
 *
 * <p>The service owns three things the pure {@link WaiverEvaluation} cannot: the clock, the
 * database, and the ledger. Everything that decides whether a waiver applies stays in the pure
 * function, so the decision is testable without any of those.
 */
@Service
public class WaiverService {

    /**
     * The gateway expiring a waiver on its own (GW_AUDIT_0007). Named rather than spelled inline, so
     * {@code AdminAuditLogger} can declare it as one of the gateway's own actors and type its
     * ledger entries {@code system} instead of leaving a magic string in the identity column.
     */
    public static final String SYSTEM_ACTOR = "system";

    /** How far ahead a waiver's expiry may lie; a constant because no deployment has tuned one. */
    public static final Duration MAX_LIFETIME = Duration.ofDays(90);

    /** Ledger events, so the auditor's grep terms are one list rather than scattered literals. */
    public static final String EVENT_CREATED = "waiver-created";

    public static final String EVENT_REVOKED = "waiver-revoked";
    public static final String EVENT_EXPIRED = "waiver-expired";
    public static final String EVENT_APPLIED = "waiver-applied";

    private final WaiverRepository waiverRepository;
    private final VettingRepository vettingRepository;
    private final SnapshotRepository snapshotRepository;
    private final MarketplaceRepository marketplaceRepository;
    private final AdminAuditLogger auditLogger;
    private final ApplicationEventPublisher events;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private SnapshotFactsRepository factsRepository;

    public WaiverService(
            WaiverRepository waiverRepository,
            VettingRepository vettingRepository,
            SnapshotRepository snapshotRepository,
            MarketplaceRepository marketplaceRepository,
            AdminAuditLogger auditLogger,
            ApplicationEventPublisher events) {
        this.waiverRepository = waiverRepository;
        this.vettingRepository = vettingRepository;
        this.snapshotRepository = snapshotRepository;
        this.marketplaceRepository = marketplaceRepository;
        this.auditLogger = auditLogger;
        this.events = events;
    }

    /**
     * Records a waiver against a finding seen on a snapshot (GW_VETTING_0007, GW_VETTING_0011).
     *
     * <p>Anchoring creation to the snapshot rather than to a marketplace name is what makes
     * mis-scoping unrepresentable: the marketplace and — for a snapshot-scoped waiver — the commit
     * SHA are read from the snapshot row, so no request can pair a marketplace with a SHA that
     * does not belong to it.
     *
     * @param scopeValue the path for a path-scoped waiver; ignored for a snapshot-scoped one,
     *     which always takes the snapshot's own SHA
     */
    @Requirements({"GW_VETTING_0007", "GW_VETTING_0011"})
    public Waiver create(
            long snapshotId,
            String ruleId,
            WaiverScope scope,
            String scopeValue,
            String justification,
            Instant expiresAt,
            String approver) {
        return create(snapshotId, ruleId, scope, scopeValue, justification, expiresAt, approver, null, null);
    }

    /**
     * {@link #create(long, String, WaiverScope, String, String, Instant, String)}, optionally narrowed
     * to one finding group (GW_VETTING_0042): with {@code content} set the waiver covers only findings
     * of the rule on that blob and line, and it must be snapshot-scoped.
     *
     * @param content the group's git blob id, or {@code null} for a waiver on the rule alone
     * @param line the group's line, or {@code null} when it has none
     */
    @Requirements({"GW_VETTING_0007", "GW_VETTING_0011", "GW_VETTING_0042"})
    public Waiver create(
            long snapshotId,
            String ruleId,
            WaiverScope scope,
            String scopeValue,
            String justification,
            Instant expiresAt,
            String approver,
            String content,
            Integer line) {
        Snapshot snapshot =
                snapshotRepository.findById(snapshotId).orElseThrow(() -> new SnapshotNotFoundException(snapshotId));
        if (ruleId == null || ruleId.isBlank()) {
            throw new WaiverValidationException("a waiver must name the finding rule it accepts");
        }
        if (ruleId.trim().equals("vetter-not-run") || ruleId.trim().equals("vetter-not-reached")) {
            throw new WaiverValidationException("a vetter that did not run cannot be waived");
        }
        if (scope == null) {
            throw new WaiverValidationException("a waiver must name its scope: snapshot or path");
        }
        if (justification == null || justification.isBlank()) {
            throw new WaiverValidationException("a waiver must carry a justification");
        }
        if (approver == null || approver.isBlank()) {
            throw new WaiverValidationException("a waiver must carry the identity accepting the risk");
        }
        // The whole point of the feature: there is no way to express "forever".
        if (expiresAt == null) {
            throw new WaiverValidationException("a waiver must carry an expiry; unlimited waivers are not accepted");
        }
        Instant now = Instant.now();
        if (!expiresAt.isAfter(now)) {
            throw new WaiverValidationException("a waiver's expiry must be in the future");
        }
        if (expiresAt.isAfter(now.plus(MAX_LIFETIME))) {
            throw new WaiverValidationException("a waiver may run for at most %d days; renew it rather than extend it"
                    .formatted(MAX_LIFETIME.toDays()));
        }
        if (content != null && scope != WaiverScope.SNAPSHOT) {
            throw new WaiverValidationException("a finding-group waiver is scoped to this snapshot only");
        }
        if (content != null && !Waiver.BLOB_ID.matcher(content).matches()) {
            throw new WaiverValidationException("a finding-group waiver must name the group's git blob id");
        }
        if (line != null && (content == null || line < 1)) {
            throw new WaiverValidationException("a finding-group line must be positive and come with the blob id");
        }
        String value = scope == WaiverScope.SNAPSHOT ? snapshot.sha() : normalizePath(scopeValue);
        Marketplace marketplace = marketplaceRepository
                .findById(snapshot.marketplaceId())
                .orElseThrow(() ->
                        new WaiverValidationException("marketplace %d not found".formatted(snapshot.marketplaceId())));

        Waiver waiver = waiverRepository.create(
                snapshot.marketplaceId(),
                ruleId.trim(),
                scope,
                value,
                justification.trim(),
                approver,
                expiresAt,
                content,
                line);
        if (NameCollisionGate.RULE_ID.equals(waiver.ruleId())) {
            jdbc.sql("UPDATE vetting_waivers SET accepted_collisions = :pairs WHERE id = :id")
                    .param("pairs", NameCollisionGate.pairs(factsRepository, snapshotId, snapshot.marketplaceId()))
                    .param("id", waiver.id())
                    .update();
        }
        auditLogger.record(
                approver,
                marketplace.name(),
                EVENT_CREATED,
                snapshot.sha(),
                "rule=%s; scope=%s:%s%s; expires=%s"
                        .formatted(ruleId.trim(), scope.stored(), value, groupDetail(waiver), expiresAt));
        events.publishEvent(new HeldSnapshotChanged(snapshot.marketplaceId(), "waiver-created"));
        return waiver;
    }

    /** Withdraws a waiver and says so in the ledger (GW_VETTING_0009, GW_VETTING_0011). */
    @Requirements({"GW_VETTING_0009", "GW_VETTING_0011"})
    public Optional<Waiver> revoke(long waiverId, String principal) {
        Optional<Waiver> existing = waiverRepository.findById(waiverId);
        if (existing.isEmpty() || !waiverRepository.revoke(waiverId, principal)) {
            return Optional.empty();
        }
        Waiver waiver = existing.orElseThrow();
        auditLogger.record(
                principal,
                waiver.marketplace(),
                EVENT_REVOKED,
                waiver.scope() == WaiverScope.SNAPSHOT ? waiver.scopeValue() : null,
                "rule=%s; scope=%s:%s%s"
                        .formatted(waiver.ruleId(), waiver.scope().stored(), waiver.scopeValue(), groupDetail(waiver)));
        // Re-read so the caller sees the revocation stamp rather than the pre-revocation row.
        return waiverRepository.findById(waiverId);
    }

    public List<Waiver> byMarketplace(long marketplaceId) {
        return waiverRepository.byMarketplace(marketplaceId);
    }

    /** Every waiver of the marketplace a snapshot belongs to, whether active or not. */
    public List<Waiver> forSnapshot(Snapshot snapshot) {
        return waiverRepository.byMarketplace(snapshot.marketplaceId());
    }

    /**
     * The snapshot's effective vetting outcome as of now (GW_VETTING_0008, GW_VETTING_0009) — the value the
     * approval gate and the reviewer surface both consult. Read at every call, never cached: that
     * is what makes an expired waiver stop suppressing without a scheduler.
     */
    @Requirements({"GW_VETTING_0008", "GW_VETTING_0009"})
    public WaiverEvaluation.Effect evaluate(long snapshotId) {
        return snapshotRepository.findById(snapshotId).map(this::evaluate).orElseGet(WaiverEvaluation::noRun);
    }

    /** {@link #evaluate(long)} for a snapshot already in hand. */
    @Requirements({"GW_VETTING_0008", "GW_VETTING_0009"})
    public WaiverEvaluation.Effect evaluate(Snapshot snapshot) {
        return WaiverEvaluation.evaluate(
                vettingRepository.latestRun(snapshot.id()).orElse(null),
                waiverRepository.byMarketplace(snapshot.marketplaceId()),
                snapshot.sha(),
                Instant.now());
    }

    /** As {@link #evaluate(Snapshot)}, over one given run rather than whichever is latest by now. */
    @Requirements({"GW_VETTING_0008", "GW_VETTING_0009"})
    public WaiverEvaluation.Effect evaluate(Snapshot snapshot, VettingRepository.Run run) {
        return WaiverEvaluation.evaluate(
                run, waiverRepository.byMarketplace(snapshot.marketplaceId()), snapshot.sha(), Instant.now());
    }

    /**
     * Appends one {@code waiver-applied} entry per waiver that suppressed a finding for this
     * approval (GW_VETTING_0011) — the "use" half of the lifecycle, and the entry that lets an auditor
     * answer "why is a snapshot with a critical finding being served" from the ledger alone.
     */
    @Requirements({"GW_VETTING_0011"})
    public void recordUse(String marketplace, String sha, String principal, List<WaiverEvaluation.Suppression> used) {
        for (WaiverEvaluation.Suppression suppression : used) {
            auditLogger.record(
                    principal,
                    marketplace,
                    EVENT_APPLIED,
                    sha,
                    "waiver=%d; rule=%s; location=%s; approvedBy=%s; expires=%s"
                            .formatted(
                                    suppression.waiverId(),
                                    suppression.ruleId(),
                                    suppression.location(),
                                    suppression.approvedBy(),
                                    suppression.expiresAt()));
        }
    }

    /**
     * Notes newly-lapsed waivers in the ledger, once each (GW_VETTING_0011). Carries no gate authority:
     * expiry is already in force the moment {@link #evaluate(long)} next runs, so this pass only
     * decides whether the lapse is *visible* in the ledger, never whether it applies.
     *
     * @return how many waivers were recorded as expired
     */
    @Requirements({"GW_VETTING_0011"})
    public int sweepExpired(int batchSize) {
        return recordExpiries(waiverRepository.newlyExpired(Instant.now(), batchSize));
    }

    /**
     * Announces the lapses in a batch that has already been read, and reports how many it
     * announced. Separate from the read because the read is where two passes converge: replicas
     * that poll a second apart hold the same batch, and what has to be true is that the batch
     * being held twice produces one ledger entry, not two.
     */
    public int recordExpiries(List<Waiver> expired) {
        int recorded = 0;
        for (Waiver waiver : expired) {
            // The stamp first, and the entry only if this pass won it. The other order writes one
            // ledger entry per pass and stamps once, so a concurrent pass announces the same lapse
            // twice; the count returned has to follow the stamp for the same reason.
            if (!waiverRepository.markExpiryRecorded(waiver.id())) {
                continue;
            }
            auditLogger.record(
                    SYSTEM_ACTOR,
                    waiver.marketplace(),
                    EVENT_EXPIRED,
                    waiver.scope() == WaiverScope.SNAPSHOT ? waiver.scopeValue() : null,
                    "rule=%s; scope=%s:%s; approvedBy=%s; expired=%s"
                            .formatted(
                                    waiver.ruleId(),
                                    waiver.scope().stored(),
                                    waiver.scopeValue(),
                                    waiver.approvedBy(),
                                    waiver.expiresAt()));
            recorded++;
        }
        return recorded;
    }

    /** The group qualifier as the ledger records it, or nothing for a waiver on the rule alone. */
    private static String groupDetail(Waiver waiver) {
        if (waiver.content() == null) {
            return "";
        }
        return waiver.line() == null
                ? "; content=%s".formatted(waiver.content())
                : "; content=%s:%d".formatted(waiver.content(), waiver.line());
    }

    /**
     * A path scope must name something, and must not climb out of the snapshot. {@code ..} is
     * refused rather than resolved: a waiver whose meaning depends on path arithmetic is a waiver
     * nobody can review by reading it.
     */
    private static String normalizePath(String scopeValue) {
        if (scopeValue == null || scopeValue.isBlank()) {
            throw new WaiverValidationException("a path-scoped waiver must name a path");
        }
        String value = scopeValue.trim().replace('\\', '/');
        while (value.startsWith("/")) {
            value = value.substring(1);
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.isEmpty()) {
            throw new WaiverValidationException(
                    "a path-scoped waiver must name a path; the whole marketplace is not a scope");
        }
        for (String segment : value.split("/")) {
            if ("..".equals(segment)) {
                throw new WaiverValidationException("a waiver path must not contain '..'");
            }
        }
        return value;
    }
}
