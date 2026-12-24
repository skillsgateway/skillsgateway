package dev.skillsgateway.server.persistence;

import dev.skillsgateway.server.ingestion.SnapshotClosure;
import io.github.reqstool.annotations.Requirements;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class SnapshotRepository {

    /**
     * The states retention may remove, spelled out rather than expressed as "not approved"
     * (GW_RETENTION_0003, GW_VETTING_0013). Every future state must be added here on purpose to become deletable;
     * a negation would have let {@code revoked} in without anyone deciding that it should be.
     */
    private static final String DELETABLE_STATES = "('held', 'rejected', 'revoked')";

    /**
     * The snapshot half of the composite read below. {@code candidates} selects a computed
     * {@code reason} alongside {@code snapshots.*}; a surplus column is ignored by the mapper
     * (pinned in {@code DataClassRowMapperTests}), so only the composition is hand-written.
     */
    private static final RowMapper<Snapshot> SNAPSHOT = DataClassRowMapper.newInstance(Snapshot.class);

    private final JdbcClient jdbc;
    private final SnapshotClosureRepository closures;

    public SnapshotRepository(JdbcClient jdbc, SnapshotClosureRepository closures) {
        this.jdbc = jdbc;
        this.closures = closures;
    }

    /**
     * Records a snapshot together with the identity that triggered its ingestion (GW_APPROVAL_0010). The
     * actor is a column rather than a ledger lookup because the four-eyes rule reads it as an
     * authorization input, and null is a legitimate value: a snapshot whose actor was never
     * recorded conflicts with nobody.
     */
    @Requirements({"GW_APPROVAL_0010", "GW_FACADE_0009"})
    public Snapshot create(long marketplaceId, String sha, String state, String violation, String ingestedBy) {
        return insert(marketplaceId, sha, sha, state, violation, ingestedBy);
    }

    /**
     * As above, for a snapshot whose served commit is not the ingested one: the upstream commit is
     * recorded beside it on every snapshot this method creates (GW_INGEST_0030.2), and the closure it
     * resolved — when there is one — is written in the same transaction (GW_INGEST_0030.3), so a
     * snapshot with external content and no record of what that content is cannot come out of this
     * method half-made. The duplicate-key race the caller already handles rolls the closure back
     * with the row.
     *
     * @param closure the resolved closure, or null for a snapshot that resolved nothing
     * @param fetchedFrom the URL the content was fetched from
     * @throws MarketplaceUrlChangedException if the marketplace no longer has that URL
     */
    @Requirements({"GW_APPROVAL_0010", "GW_FACADE_0009", "GW_INGEST_0030.2", "GW_INGEST_0030.3", "GW_INGEST_0066"})
    @Transactional
    public Snapshot create(
            long marketplaceId,
            String sha,
            String upstreamSha,
            String state,
            String violation,
            String ingestedBy,
            SnapshotClosure closure,
            String fetchedFrom) {
        return create(marketplaceId, sha, upstreamSha, state, violation, ingestedBy, closure, fetchedFrom, null);
    }

    /**
     * As above, recording where a redirect moved the fetch off the registered repository, with the
     * row, so no snapshot fetched that way exists without the record of it.
     *
     * @param upstreamMovedTo the first request outside the registered repository, or null
     */
    @Requirements({"GW_APPROVAL_0044.2"})
    @Transactional
    public Snapshot create(
            long marketplaceId,
            String sha,
            String upstreamSha,
            String state,
            String violation,
            String ingestedBy,
            SnapshotClosure closure,
            String fetchedFrom,
            String upstreamMovedTo) {
        requireFetchedFromCurrentUrl(marketplaceId, fetchedFrom);
        Snapshot snapshot = insert(marketplaceId, sha, upstreamSha, state, violation, ingestedBy);
        if (closure != null && !closure.isEmpty()) {
            closures.record(snapshot.id(), closure);
        }
        if (upstreamMovedTo != null) {
            jdbc.sql("UPDATE snapshots SET upstream_moved_to = :movedTo WHERE id = :id")
                    .param("movedTo", upstreamMovedTo)
                    .param("id", snapshot.id())
                    .update();
        }
        return snapshot;
    }

    /** Where a redirect moved this snapshot's fetch off the registered repository, if it did. */
    public Optional<String> upstreamMovedTo(long snapshotId) {
        return jdbc.sql("SELECT upstream_moved_to FROM snapshots WHERE id = :id")
                .param("id", snapshotId)
                .query(String.class)
                .optional();
    }

    /**
     * The marketplace's URL is still the one the content came from (GW_INGEST_0066). Read under a share
     * lock, which a URL change's exclusive one waits for and which waits for it, so a change cannot
     * commit between this check and the insert; the foreign key's own lock is taken only at the
     * insert, too late for a check made before it.
     */
    @Requirements({"GW_INGEST_0066"})
    private void requireFetchedFromCurrentUrl(long marketplaceId, String fetchedFrom) {
        boolean current = jdbc.sql("SELECT url IS NOT DISTINCT FROM CAST(:fetchedFrom AS TEXT) FROM marketplaces"
                        + " WHERE id = :marketplaceId FOR SHARE")
                .param("fetchedFrom", fetchedFrom)
                .param("marketplaceId", marketplaceId)
                .query(Boolean.class)
                .optional()
                // No row at all is the foreign key's to refuse, not a URL that changed.
                .orElse(true);
        if (!current) {
            throw new MarketplaceUrlChangedException(marketplaceId);
        }
    }

    private Snapshot insert(
            long marketplaceId, String sha, String upstreamSha, String state, String violation, String ingestedBy) {
        return jdbc.sql("INSERT INTO snapshots (marketplace_id, sha, upstream_sha, state, violation, created_at,"
                        + " ingested_by) VALUES (:marketplaceId, :sha, :upstreamSha, :state::snapshot_state,"
                        + " :violation, :now, :ingestedBy) RETURNING *")
                .param("marketplaceId", marketplaceId)
                .param("ingestedBy", ingestedBy)
                .param("sha", sha)
                .param("upstreamSha", upstreamSha)
                .param("state", state)
                .param("violation", violation)
                .param("now", OffsetDateTime.now())
                .query(Snapshot.class)
                .single();
    }

    public Optional<Snapshot> findById(long id) {
        return jdbc.sql("SELECT * FROM snapshots WHERE id = :id")
                .param("id", id)
                .query(Snapshot.class)
                .optional();
    }

    /** Remembers a commit ID served in place of {@code sha} (GW_FACADE_0045). */
    public void recordServedSha(String marketplace, String sha, String served) {
        jdbc.sql("UPDATE snapshots SET served_shas = array_append(served_shas, :served)"
                        + " WHERE sha = :sha AND NOT (:served = ANY(served_shas))"
                        + " AND marketplace_id IN (SELECT id FROM marketplaces WHERE name = :marketplace)")
                .param("served", served)
                .param("sha", sha)
                .param("marketplace", marketplace)
                .update();
    }

    public Optional<Snapshot> findByMarketplaceAndSha(long marketplaceId, String sha) {
        return jdbc.sql("SELECT * FROM snapshots WHERE marketplace_id = :marketplaceId AND sha = :sha")
                .param("marketplaceId", marketplaceId)
                .param("sha", sha)
                .query(Snapshot.class)
                .optional();
    }

    /** The marketplace's newest snapshot that is not deleted, whatever its state. */
    public Optional<Snapshot> newestLive(long marketplaceId) {
        return jdbc.sql("SELECT * FROM snapshots WHERE marketplace_id = :marketplaceId AND deleted_at IS NULL"
                        + " ORDER BY id DESC LIMIT 1")
                .param("marketplaceId", marketplaceId)
                .query(Snapshot.class)
                .optional();
    }

    /**
     * Stores why automatic approval last skipped the snapshot (GW_APPROVAL_0044.11).
     *
     * @return whether the reason changed, which is when the skip is ledgered
     */
    public boolean recordAutoApprovalSkip(long id, String reason) {
        return jdbc.sql("UPDATE snapshots SET auto_approval_skip_reason = :reason"
                                + " WHERE id = :id AND state = 'held'"
                                + " AND auto_approval_skip_reason IS DISTINCT FROM :reason")
                        .param("id", id)
                        .param("reason", reason)
                        .update()
                == 1;
    }

    public List<Snapshot> listByMarketplace(long marketplaceId) {
        return jdbc.sql("SELECT * FROM snapshots WHERE marketplace_id = :marketplaceId ORDER BY id")
                .param("marketplaceId", marketplaceId)
                .query(Snapshot.class)
                .list();
    }

    /**
     * {@link #listByMarketplace} for many marketplaces in one query: each id maps to its snapshots
     * in the same order, and an id with none maps to an empty list.
     */
    public Map<Long, List<Snapshot>> listByMarketplaces(Collection<Long> marketplaceIds) {
        Map<Long, List<Snapshot>> byMarketplace = new HashMap<>();
        marketplaceIds.forEach(id -> byMarketplace.put(id, new ArrayList<>()));
        if (marketplaceIds.isEmpty()) {
            return byMarketplace;
        }
        jdbc.sql("SELECT * FROM snapshots WHERE marketplace_id IN (:marketplaceIds) ORDER BY id")
                .param("marketplaceIds", List.copyOf(marketplaceIds))
                .query(Snapshot.class)
                .list()
                .forEach(snapshot -> byMarketplace.get(snapshot.marketplaceId()).add(snapshot));
        return byMarketplace;
    }

    /**
     * Reviewer decision with the state machine enforced: {@code held -> approved | rejected} and
     * {@code revoked -> approved | rejected}. A rejected (policy-violating) snapshot can never
     * become approved, and an approved snapshot is never re-decided in place — only revocation
     * moves it, and only {@link #revoke} does that.
     *
     * <p>A revoked snapshot is decidable again on purpose (GW_VETTING_0013): retraction must be reversible
     * by a person, and the only route back is this method — a fresh decision with a fresh reviewer
     * and timestamp, behind the same effective-vetting gate every approval passes. The revocation
     * stamps are cleared by the transition, so a re-published snapshot never carries a revocation
     * marker that no longer holds; what it was revoked for stays in the ledger.
     */
    @Requirements({"GW_FACADE_0009", "GW_INGEST_0034", "GW_APPROVAL_0031", "GW_APPROVAL_0034", "GW_APPROVAL_0035"})
    @Transactional
    public Snapshot decide(Snapshot expected, String newState, String reviewer) {
        long id = expected.id();
        Snapshot snapshot = expected;
        // Shares the marketplace row with a concurrent removal (GW_INGEST_0034), which takes it
        // exclusively: a decision either commits before the removal stamps the row, and is withdrawn
        // by it, or waits for the stamp and is refused here. Without the lock the two are write skew.
        boolean live = jdbc.sql("SELECT deleted_at IS NULL FROM marketplaces WHERE id = :marketplaceId FOR SHARE")
                .param("marketplaceId", snapshot.marketplaceId())
                .query(Boolean.class)
                .single();
        if (!live) {
            throw new MarketplaceRemovedException(id);
        }
        if (!snapshot.decidable()) {
            throw new IllegalStateException("invalid transition %s -> %s".formatted(snapshot.state(), newState));
        }
        if (!Snapshot.APPROVED.equals(newState) && !Snapshot.REJECTED.equals(newState)) {
            throw new IllegalStateException("invalid target state " + newState);
        }
        // A deleted snapshot is outside re-vetting, withdrawal and the name-collision estate, so it is
        // restored before it is decided (GW_APPROVAL_0034); the statement checks again for a concurrent delete.
        if (snapshot.deleted()) {
            throw new IllegalStateException("snapshot %d is deleted; restore it before deciding it".formatted(id));
        }
        // The withdrawal is what refuses re-approval of the commit and what retention keeps
        // (GW_APPROVAL_0035); rejecting would erase it, and only a reversal lifts it.
        if (Snapshot.REJECTED.equals(newState) && Snapshot.REVOKED_ADMINISTRATIVELY.equals(snapshot.revokedKind())) {
            throw new IllegalStateException(
                    "snapshot %d was withdrawn by an administrator and stays withdrawn until one reverses it"
                            .formatted(id));
        }
        // Compare-and-set on the row the caller judged (GW_APPROVAL_0031): a withdrawal, approval or
        // rejection that landed since then is never written over, and the caller is told instead.
        // Every revocation stamps a fresh revoked_at, so it tells one revoked row from another.
        return jdbc.sql(
                        "UPDATE snapshots SET state = :state::snapshot_state, decided_by = :reviewer, decided_at = :now,"
                                + " revoked_at = NULL, revoked_by = NULL, revoked_kind = NULL, violation = NULL"
                                + " WHERE id = :id AND state = :expected::snapshot_state"
                                + " AND revoked_at IS NOT DISTINCT FROM CAST(:revokedAt AS timestamptz)"
                                + " AND deleted_at IS NULL RETURNING *")
                .param("state", newState)
                .param("reviewer", reviewer)
                .param("now", OffsetDateTime.now())
                .param("id", id)
                .param("expected", expected.state())
                .param(
                        "revokedAt",
                        expected.revokedAt() == null
                                ? null
                                : expected.revokedAt().atOffset(ZoneOffset.UTC))
                .query(Snapshot.class)
                .optional()
                .orElseThrow(() -> new IllegalStateException(
                        "snapshot %d changed while it was being decided; reload it and decide again".formatted(id)));
    }

    /**
     * Puts a row back exactly as it was before an approval that could not be published (GW_APPROVAL_0012).
     *
     * <p>{@code decide} commits before publication, and it also clears {@code revoked_at},
     * {@code revoked_by} and {@code violation} — so an approval that then fails to publish leaves a
     * row claiming a publication that never happened, and, when the snapshot had been revoked
     * before, one whose revocation stamps have been erased while the ledger still carries them.
     * This is the compensation: every field {@code decide} touched is restored from the row as it
     * was read before the decision.
     *
     * <p>Deliberately not {@link #revoke(long, String, String)}. That is the retroactive-quarantine
     * transition and stamps a revoker and a violation; a publication that failed is not a policy
     * revocation, and recording it as one would put a fabricated revocation in front of an auditor.
     *
     * <p>The {@code state = 'approved'} predicate is in the statement, so a concurrent revocation or
     * a second attempt cannot be clobbered by this repair.
     *
     * @param before the row as it was before {@code decide} was called
     * @return the restored snapshot, or empty when the row was no longer {@code approved} — which
     *     means something else decided it in the meantime and the caller must not claim to have
     *     repaired anything
     */
    @Requirements({"GW_APPROVAL_0012"})
    @Transactional
    public Optional<Snapshot> undecide(Snapshot before) {
        return jdbc.sql("UPDATE snapshots SET state = :state::snapshot_state, violation = :violation,"
                        + " revoked_at = :revokedAt, revoked_by = :revokedBy,"
                        + " decided_by = :decidedBy, decided_at = :decidedAt"
                        + " WHERE id = :id AND state = :approved::snapshot_state RETURNING *")
                .param("state", before.state())
                .param("violation", before.violation())
                .param("revokedAt", at(before.revokedAt()))
                .param("revokedBy", before.revokedBy())
                .param("decidedBy", before.decidedBy())
                .param("decidedAt", at(before.decidedAt()))
                .param("id", before.id())
                .param("approved", Snapshot.APPROVED)
                .query(Snapshot.class)
                .optional();
    }

    private static OffsetDateTime at(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    /**
     * Retroactive quarantine (GW_VETTING_0013): the one transition out of {@code approved}. The
     * {@code state = 'approved'} predicate is in the statement rather than in the caller, so a
     * concurrent revocation or a second sweep pass cannot revoke the same snapshot twice, and
     * nothing that is not currently approved can be revoked at all.
     *
     * @return the revoked snapshot, or empty when it was not approved (already revoked, or never
     *     approved) — which the caller must treat as "someone else got there first", not an error
     */
    @Requirements({"GW_FACADE_0009", "GW_APPROVAL_0015"})
    public Optional<Snapshot> revoke(long id, String actor, String violation, String kind) {
        return jdbc.sql("UPDATE snapshots SET state = :state::snapshot_state, revoked_at = :now, revoked_by = :actor,"
                        + " revoked_kind = :kind::snapshot_revocation_kind, violation = :violation"
                        + " WHERE id = :id AND state = :approved::snapshot_state RETURNING *")
                .param("state", Snapshot.REVOKED)
                .param("now", OffsetDateTime.now())
                .param("actor", actor)
                .param("violation", violation)
                .param("kind", kind)
                .param("id", id)
                .param("approved", Snapshot.APPROVED)
                .query(Snapshot.class)
                .optional();
    }

    /**
     * The administrative revocation standing against a marketplace's commit, if there is one
     * (GW_APPROVAL_0017). Returns the revocation rather than a boolean because both callers have to
     * name it: an approval refusal that does not say what was withdrawn, by whom and why reads as a
     * defect, and a reviewer who thinks they have hit a defect looks for a way round it.
     *
     * <p>Derived from the snapshot row rather than held in a denylist, so it cannot disagree with
     * the revocation it describes. That is also why {@link #purge} refuses to delete such a row
     * (GW_RETENTION_0008): the row is the block.
     */
    @Requirements({"GW_APPROVAL_0017"})
    public Optional<Snapshot> administrativeRevocationOf(long marketplaceId, String sha) {
        // A removed marketplace of the same name leaves its withdrawals behind, except the ones the
        // removal itself made.
        return jdbc.sql("SELECT s.* FROM snapshots s JOIN marketplaces m ON m.id = s.marketplace_id"
                        + " JOIN marketplaces live ON live.id = :marketplaceId AND live.name = m.name"
                        + " WHERE s.sha = :sha AND s.state = :revoked::snapshot_state"
                        + " AND s.revoked_kind = :kind::snapshot_revocation_kind"
                        + " AND (m.id = live.id OR NOT s.revoked_by_removal)"
                        + " ORDER BY s.revoked_at DESC LIMIT 1")
                .param("marketplaceId", marketplaceId)
                .param("sha", sha)
                .param("revoked", Snapshot.REVOKED)
                .param("kind", Snapshot.REVOKED_ADMINISTRATIVELY)
                .query(Snapshot.class)
                .optional();
    }

    /**
     * The approved snapshot a marketplace would fall back to if the one it is serving were
     * withdrawn (GW_APPROVAL_0016): its most recent approved snapshot other than the named one,
     * ignoring soft-deleted rows, whose content has been reclaimed and cannot be served.
     *
     * <p>Returned as an option rather than defaulted to "serve nothing", because a caller who asked
     * to roll back and cannot is refused rather than quietly given the other outcome.
     */
    @Requirements({"GW_APPROVAL_0016"})
    public Optional<Snapshot> previousApproved(long marketplaceId, long excludingSnapshotId) {
        return previousApproved(marketplaceId, List.of(excludingSnapshotId));
    }

    /** The newest live approved snapshot of a marketplace that is none of {@code excluding}. */
    public Optional<Snapshot> previousApproved(long marketplaceId, Collection<Long> excluding) {
        return jdbc.sql("SELECT * FROM snapshots WHERE marketplace_id = :marketplaceId"
                        + " AND id NOT IN (:excluding) AND state = :approved::snapshot_state AND deleted_at IS NULL"
                        + " ORDER BY id DESC LIMIT 1")
                .param("marketplaceId", marketplaceId)
                .param("excluding", List.copyOf(excluding))
                .param("approved", Snapshot.APPROVED)
                .query(Snapshot.class)
                .optional();
    }

    /**
     * Live snapshots approved by {@code approver} at or after {@code since}, newest decision first
     * (GW_APPROVAL_0044.14).
     */
    public List<Snapshot> approvedBySince(String approver, Instant since) {
        return jdbc.sql("SELECT * FROM snapshots WHERE state = :approved::snapshot_state AND decided_by = :approver"
                        + " AND decided_at >= :since AND deleted_at IS NULL ORDER BY decided_at DESC, id DESC")
                .param("approved", Snapshot.APPROVED)
                .param("approver", approver)
                .param("since", since.atOffset(ZoneOffset.UTC))
                .query(Snapshot.class)
                .list();
    }

    /**
     * The continuous re-vetting queue (GW_VETTING_0012): live approved snapshots whose most recent chain
     * run is older than {@code cutoff}, oldest first, and a snapshot that has never been vetted
     * before all of them.
     *
     * <p>Oldest-run-first is what makes a bounded batch fair: every approved snapshot is reached in
     * turn, so no snapshot can be starved by a large estate, and no tick re-vets the whole estate.
     * Only {@code approved} snapshots are returned — nothing else is being served, so nothing else
     * can be retroactively quarantined — and soft-deleted ones are excluded because re-vetting
     * content that is on its way out would spend the budget on the wrong snapshots.
     */
    public List<Snapshot> dueRevet(Instant cutoff, int limit) {
        return jdbc.sql("SELECT s.* FROM snapshots s"
                        + " LEFT JOIN LATERAL (SELECT MAX(r.started_at) AS last_run FROM vetting_runs r"
                        + "   WHERE r.snapshot_id = s.id) latest ON TRUE"
                        + " WHERE s.state = :approved::snapshot_state AND s.deleted_at IS NULL"
                        + " AND (latest.last_run IS NULL OR latest.last_run < :cutoff)"
                        + " ORDER BY latest.last_run ASC NULLS FIRST, s.id LIMIT :limit")
                .param("approved", Snapshot.APPROVED)
                .param("cutoff", cutoff.atOffset(ZoneOffset.UTC))
                .param("limit", limit)
                .query(Snapshot.class)
                .list();
    }

    /** Every live approved snapshot of one marketplace: what a manual marketplace re-vet covers. */
    public List<Snapshot> approvedByMarketplace(long marketplaceId) {
        return jdbc.sql("SELECT * FROM snapshots WHERE marketplace_id = :marketplaceId"
                        + " AND state = :approved::snapshot_state AND deleted_at IS NULL ORDER BY id")
                .param("marketplaceId", marketplaceId)
                .param("approved", Snapshot.APPROVED)
                .query(Snapshot.class)
                .list();
    }

    /**
     * The newest live approved snapshot of one marketplace other than {@code excludingId}: the
     * baseline a content diff is taken against (GW_INGEST_0022).
     *
     * <p>"Approved and not deleted" is the same predicate {@link #approvedByMarketplace} uses, so
     * approved means one thing in this repository. The exclusion is what keeps a snapshot from
     * being its own baseline — a revoked-then-re-reviewed snapshot is approved history, and
     * diffing it against itself would report a review with nothing in it.
     */
    @Requirements({"GW_INGEST_0022"})
    public Optional<Snapshot> latestApprovedByMarketplace(long marketplaceId, long excludingId) {
        return jdbc.sql("SELECT * FROM snapshots WHERE marketplace_id = :marketplaceId"
                        + " AND state = :approved::snapshot_state AND deleted_at IS NULL"
                        + " AND id <> :excludingId ORDER BY id DESC LIMIT 1")
                .param("marketplaceId", marketplaceId)
                .param("approved", Snapshot.APPROVED)
                .param("excludingId", excludingId)
                .query(Snapshot.class)
                .optional();
    }

    /**
     * Snapshots a retention policy would delete for one marketplace, each with the criterion that
     * selected it (GW_RETENTION_0001).
     *
     * <p>Three guarantees are in the SQL rather than in the caller, so no code path can lose them:
     * an {@code approved} snapshot is never returned (GW_RETENTION_0003), an already-deleted snapshot is
     * never returned twice, and a snapshot served through the facade since {@code idleCutoff} is
     * vetoed regardless of which criterion matched it.
     *
     * <p>The idle veto matches the fetch on marketplace <em>and</em> commit, not on the commit
     * alone. A SHA is not unique across marketplaces — a fork, a mirror, or the same upstream
     * registered twice all carry it — and the facade serves per marketplace, so a fetch of one
     * marketplace says nothing about whether another marketplace's identically-pinned snapshot is
     * still in use. Vetoing on the SHA alone let any marketplace's traffic hold every other
     * marketplace's snapshots in quarantine indefinitely.
     *
     * <p>Deletable states are named explicitly rather than written as "not approved" (GW_VETTING_0013):
     * {@code revoked} joined the state machine after retention did, and a categorical guard phrased
     * as a negation would have admitted it silently. It <em>is</em> admitted — a revoked snapshot is
     * not served, so removing it destroys nothing anyone can fetch — but only through the
     * {@code superseded} criterion, never {@code held-too-long}, which names {@code held} itself.
     * The idle veto still applies to it, which is what keeps a snapshot around while the consumers
     * that fetched it before the revocation are still recent.
     */
    public List<Candidate> candidates(
            long marketplaceId,
            String marketplaceName,
            boolean heldEnabled,
            Instant heldCutoff,
            boolean supersededEnabled,
            Instant supersededCutoff,
            Instant idleCutoff,
            int limit) {
        String heldMatch = "(:heldEnabled AND s.state = 'held' AND s.created_at < :heldCutoff)";
        String supersededMatch = "(:supersededEnabled AND s.created_at < :supersededCutoff AND EXISTS ("
                + " SELECT 1 FROM snapshots newer WHERE newer.marketplace_id = s.marketplace_id"
                + " AND newer.id > s.id AND newer.state = 'approved'))";
        return jdbc.sql("SELECT s.*, CASE WHEN " + heldMatch + " THEN '" + Candidate.HELD_TOO_LONG + "'"
                        + " ELSE '" + Candidate.SUPERSEDED + "' END AS reason FROM snapshots s"
                        + " WHERE s.marketplace_id = :marketplaceId"
                        + " AND s.state IN " + DELETABLE_STATES
                        + " AND s.deleted_at IS NULL"
                        + " AND (" + heldMatch + " OR " + supersededMatch + ")"
                        + " AND NOT EXISTS (SELECT 1 FROM fetch_log f WHERE f.sha = s.sha"
                        + " AND f.marketplace = :marketplaceName"
                        + " AND f.source <> 'admin' AND f.ts > :idleCutoff)"
                        + " ORDER BY s.id LIMIT :limit")
                .param("marketplaceId", marketplaceId)
                .param("marketplaceName", marketplaceName)
                .param("heldEnabled", heldEnabled)
                .param("heldCutoff", heldCutoff.atOffset(ZoneOffset.UTC))
                .param("supersededEnabled", supersededEnabled)
                .param("supersededCutoff", supersededCutoff.atOffset(ZoneOffset.UTC))
                .param("idleCutoff", idleCutoff.atOffset(ZoneOffset.UTC))
                .param("limit", limit)
                .query((rs, rowNum) -> new Candidate(SNAPSHOT.mapRow(rs, rowNum), rs.getString("reason")))
                .list();
    }

    /**
     * Marks the snapshot deleted, restorable until {@code purgeAfter} (GW_RETENTION_0002). Approved snapshots
     * are excluded in the statement itself, so this cannot delete served content whatever the
     * caller believes (GW_RETENTION_0003); an already-deleted snapshot keeps its original marks.
     */
    public Optional<Snapshot> softDelete(long id, String reason, Instant purgeAfter) {
        return jdbc.sql("UPDATE snapshots SET deleted_at = :now, deleted_reason = :reason,"
                        + " purge_after = :purgeAfter"
                        + " WHERE id = :id AND state IN " + DELETABLE_STATES
                        + " AND deleted_at IS NULL RETURNING *")
                .param("now", OffsetDateTime.now())
                .param("reason", reason)
                .param("purgeAfter", purgeAfter.atOffset(ZoneOffset.UTC))
                .param("id", id)
                .query(Snapshot.class)
                .optional();
    }

    /** Clears the deletion marks; the vetting state was never touched, so nothing else changes. */
    public Optional<Snapshot> restore(long id) {
        return jdbc.sql("UPDATE snapshots SET deleted_at = NULL, deleted_reason = NULL, purge_after = NULL"
                        + " WHERE id = :id AND deleted_at IS NOT NULL RETURNING *")
                .param("id", id)
                .query(Snapshot.class)
                .optional();
    }

    /** Soft-deleted snapshots whose restore window has elapsed: the compaction queue (GW_RETENTION_0004). */
    public List<Snapshot> duePurge(Instant now, int limit) {
        return jdbc.sql("SELECT * FROM snapshots WHERE deleted_at IS NOT NULL AND purge_after <= :now"
                        + " AND state IN " + DELETABLE_STATES + " ORDER BY id LIMIT :limit")
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("limit", limit)
                .query(Snapshot.class)
                .list();
    }

    /** Marks a withdrawal as the removal's own, which a successor of the name does not inherit. */
    public void markRevokedByRemoval(long id) {
        jdbc.sql("UPDATE snapshots SET revoked_by_removal = TRUE WHERE id = :id")
                .param("id", id)
                .update();
    }

    /** Takes a kept record out of the purge queue once its content is gone (GW_RETENTION_0008). */
    public boolean markReclaimed(long id) {
        return jdbc.sql("UPDATE snapshots SET purge_after = NULL WHERE id = :id AND deleted_at IS NOT NULL"
                                + " AND revoked_kind = :administrative::snapshot_revocation_kind")
                        .param("id", id)
                        .param("administrative", Snapshot.REVOKED_ADMINISTRATIVELY)
                        .update()
                > 0;
    }

    /**
     * Permanent removal of the record; the caller has already removed the git storage.
     *
     * <p>An administratively revoked record is never removed (GW_RETENTION_0008). The refusal that
     * keeps its commit from being approved again is derived from this row, so deleting it would
     * expire the withdrawal on a timer nobody connected to it: the same upstream commit would
     * ingest afterwards as an ordinary held snapshot carrying no trace that anything had been
     * withdrawn, and a reviewer would approve it in good faith with nothing refusing and nothing
     * recorded. The content is still reclaimed — that is the part worth reclaiming, and the row is
     * small and is the only thing that remembers.
     *
     * <p>A re-vetting revocation is not retained, deliberately: it is a machine verdict a later run
     * can reach again from the content itself, so nothing is lost when its row goes.
     */
    @Requirements({"GW_RETENTION_0008"})
    public boolean purge(long id) {
        return jdbc.sql(
                                "DELETE FROM snapshots WHERE id = :id AND deleted_at IS NOT NULL"
                                        + " AND state IN " + DELETABLE_STATES
                                        + " AND (revoked_kind IS NULL OR revoked_kind <> :administrative::snapshot_revocation_kind)")
                        .param("id", id)
                        .param("administrative", Snapshot.REVOKED_ADMINISTRATIVELY)
                        .update()
                > 0;
    }

    /**
     * Whether another snapshot of a marketplace with the same name pins the same commit
     * (GW_INGEST_0035). Quarantine is keyed by name, so a removed marketplace and its successor share
     * one repository and, for a commit both ingested, one pin.
     */
    @Requirements({"GW_INGEST_0035"})
    public boolean pinnedByAnotherOfTheSameName(long snapshotId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM snapshots s"
                        + " JOIN marketplaces m ON m.id = s.marketplace_id"
                        + " JOIN snapshots o ON o.sha = s.sha AND o.id <> s.id"
                        + " JOIN marketplaces om ON om.id = o.marketplace_id AND om.name = m.name"
                        + " WHERE s.id = :id)")
                .param("id", snapshotId)
                .query(Boolean.class)
                .single();
    }

    /**
     * What the gateway records about content a client says it holds (GW_FACADE_0031): one row per
     * {@code (marketplace name, sha)} pair it recognises, and no row at all for one it does not.
     *
     * <p>One round trip for the whole batch rather than a lookup per pair, because this is a poll:
     * a fleet asking hourly about what it holds must cost one indexed read each, not one per skill.
     *
     * <p>It selects the raw state and lets the caller decide what may be said about it. That is
     * deliberate — {@link HeldContent#approved()} is the single place a snapshot state becomes a
     * positive statement to a client, so a state added to {@code snapshot_state} later cannot leak
     * through as a new answer by being absent from a filter here.
     *
     * <p>Marketplace scope is <em>not</em> checked here. The caller applies it before calling, the
     * order {@code GitFacadeConfiguration.resolvePublished} establishes (GW_AUTH_0006), so an
     * out-of-scope pair never reaches a query whose timing could distinguish it.
     */
    @Requirements({"GW_FACADE_0031", "GW_INGEST_0035"})
    public List<HeldContent> heldContent(List<MarketplaceSha> pairs) {
        if (pairs.isEmpty()) {
            return List.of();
        }
        StringBuilder tuples = new StringBuilder();
        for (int i = 0; i < pairs.size(); i++) {
            tuples.append(i == 0 ? "" : ", ")
                    .append("(:m")
                    .append(i)
                    .append(", :s")
                    .append(i)
                    .append(")");
        }
        // One row per pair even when two marketplaces have held the name (GW_INGEST_0035): the live one
        // when it has approved the commit; otherwise the most recently removed one, whose withdrawal
        // tells a holder more than the successor's not-yet-decided row would; otherwise the live one.
        // A client holds the commit it was served, or the upstream one (GW_FACADE_0045): both match, and
        // the answer names the one asked about.
        var spec = jdbc.sql("SELECT DISTINCT ON (m.name, p.held) m.name AS marketplace, p.held AS sha,"
                + " s.state AS state, s.revoked_at AS revoked_at, s.deleted_at AS deleted_at,"
                + " (r.id IS NOT NULL) AS approved_over_reversed_revocation"
                + " FROM (VALUES " + tuples + ") AS p(name, held)"
                + " JOIN marketplaces m ON m.name = p.name"
                + " JOIN snapshots s ON s.marketplace_id = m.id"
                + " AND (s.sha = p.held OR p.held = ANY(s.served_shas))"
                + " LEFT JOIN snapshot_revocation_reversals r ON r.snapshot_id = s.id"
                + " ORDER BY m.name, p.held, (m.deleted_at IS NULL AND s.state = 'approved') DESC,"
                // A removed marketplace's revocation is not hidden by another's held copy.
                + " (s.state = 'revoked') DESC, (m.deleted_at IS NOT NULL) DESC, m.id DESC");
        for (int i = 0; i < pairs.size(); i++) {
            spec = spec.param("m" + i, pairs.get(i).marketplace())
                    .param("s" + i, pairs.get(i).sha());
        }
        return spec.query(HeldContent.class).list();
    }

    /** A marketplace name and a commit a client says it holds. */
    public record MarketplaceSha(String marketplace, String sha) {}

    /**
     * What the gateway records about one such commit. {@code state} is the stored state, not an
     * answer: {@link #approved()} and {@link #revoked()} are the whole vocabulary a client is told,
     * and anything else is the absence of a statement (GW_FACADE_0032).
     */
    public record HeldContent(
            String marketplace,
            String sha,
            String state,
            Instant revokedAt,
            Instant deletedAt,
            boolean approvedOverReversedRevocation) {

        /**
         * Supersession is deliberately not consulted: a later approval does not retract this one,
         * {@code refs/snapshots/<sha>} stays advertised, and the question a holder asks is whether
         * it may keep using what it has. A soft-deleted row is excluded even though an approved
         * snapshot is an absolute guard against retention today — the guarantee is elsewhere, and
         * this is the place that would have to be wrong for reclaimed content to be called served.
         */
        public boolean approved() {
            return Snapshot.APPROVED.equals(state) && deletedAt == null;
        }

        public boolean revoked() {
            return Snapshot.REVOKED.equals(state);
        }
    }

    /** A snapshot a retention policy selected, and the criterion that selected it. */
    public record Candidate(Snapshot snapshot, String reason) {

        public static final String HELD_TOO_LONG = "held-too-long";
        public static final String SUPERSEDED = "superseded";
    }
}
