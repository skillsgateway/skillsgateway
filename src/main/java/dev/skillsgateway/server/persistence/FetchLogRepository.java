package dev.skillsgateway.server.persistence;

import io.github.reqstool.annotations.Requirements;
import io.swagger.v3.oas.annotations.media.Schema;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.LongSupplier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Append-only fetch ledger: this repository intentionally offers no update or delete. */
@Repository
public class FetchLogRepository {

    private final JdbcClient jdbc;

    private final TransactionTemplate transaction;

    public FetchLogRepository(JdbcClient jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
    }

    public void append(String source, String principal, String marketplace, String event, String ref, String sha) {
        append(source, principal, marketplace, event, ref, sha, null);
    }

    /** As {@link #append}, with the free-text qualifier the entry needs (an override reason). */
    public void append(
            String source, String principal, String marketplace, String event, String ref, String sha, String detail) {
        append(source, principal, marketplace, event, ref, sha, detail, null);
    }

    /** As {@link #append}, attributing a facade entry to the token that authenticated it (GW_AUTH_0009). */
    public void append(
            String source,
            String principal,
            String marketplace,
            String event,
            String ref,
            String sha,
            String detail,
            Long tokenId) {
        append(source, principal, marketplace, event, ref, sha, detail, tokenId, ActorType.HUMAN);
    }

    /**
     * As {@link #append}, typing the actor explicitly (GW_AUDIT_0007). The value is written through a
     * cast to the {@code fetch_log_actor_type} enum, so a value outside the set is a type error
     * in the database rather than a string nobody checked.
     */
    public void append(
            String source,
            String principal,
            String marketplace,
            String event,
            String ref,
            String sha,
            String detail,
            Long tokenId,
            ActorType actorType) {
        append(source, principal, marketplace, event, ref, sha, detail, tokenId, actorType, null);
    }

    /**
     * As {@link #append}, naming the kind of credential that authenticated a facade entry
     * (GW_AUTH_0041). Null is the honest value for every entry no credential authenticated — the
     * administrative and system entries — and is written through the same explicit cast, so a
     * value outside the set is a type error in the database rather than a string nobody checked.
     */
    @Requirements({"GW_AUTH_0041"})
    public void append(
            String source,
            String principal,
            String marketplace,
            String event,
            String ref,
            String sha,
            String detail,
            Long tokenId,
            ActorType actorType,
            CredentialKind credentialKind) {
        append(source, principal, marketplace, null, event, ref, sha, detail, tokenId, actorType, credentialKind);
    }

    /**
     * The one insert. {@code marketplaceId} names which marketplace {@code marketplace} meant
     * (GW_AUDIT_0009); when the caller passes null it is resolved from the name in the same statement —
     * the live marketplace of that name, else the most recently removed one. A caller acting on a
     * marketplace that may already be removed passes the id, because once the name is registered
     * again it would resolve to the successor.
     */
    @Requirements({"GW_AUTH_0041", "GW_AUDIT_0009"})
    public void append(
            String source,
            String principal,
            String marketplace,
            Long marketplaceId,
            String event,
            String ref,
            String sha,
            String detail,
            Long tokenId,
            ActorType actorType,
            CredentialKind credentialKind) {
        jdbc.sql("INSERT INTO fetch_log"
                        + " (ts, source, principal, marketplace, marketplace_id, event, ref, sha, detail, token_id,"
                        + " actor_type, credential_kind)"
                        + " VALUES (:now, :source, :principal, :marketplace,"
                        + " COALESCE(:marketplaceId, (SELECT m.id FROM marketplaces m WHERE m.name = :marketplace"
                        + " ORDER BY (m.deleted_at IS NULL) DESC, m.id DESC LIMIT 1)),"
                        + " :event, :ref, :sha, :detail, :tokenId,"
                        + " :actorType::fetch_log_actor_type, :credentialKind::fetch_log_credential_kind)")
                .param("marketplaceId", marketplaceId, java.sql.Types.BIGINT)
                .param("actorType", actorType.value())
                .param("credentialKind", credentialKind == null ? null : credentialKind.value())
                .param("now", OffsetDateTime.now())
                .param("source", source)
                .param("principal", principal)
                .param("marketplace", marketplace)
                .param("event", event)
                .param("ref", ref)
                .param("sha", sha)
                .param("detail", detail)
                .param("tokenId", tokenId)
                .update();
    }

    /**
     * The whole ledger, untyped. **Not for a request path** — it is unbounded, and the endpoint that
     * used it is why GW_AUDIT_0008 exists. Kept for tests, which assert over a ledger of a few dozen
     * rows and want the lot.
     */
    public List<Map<String, Object>> list() {
        return jdbc.sql("SELECT * FROM fetch_log ORDER BY id").query().listOfRows();
    }

    /**
     * One page of the ledger, newest first, for the portal's browse surface (GW_AUDIT_0008).
     *
     * <p>Descending and cursored by {@code id} rather than by offset: the ledger only grows at the
     * newest end, so an offset page shifts under a reader between requests while a
     * {@code id < before} page cannot. {@code before} of zero means start at the newest entry.
     *
     * <p>Deliberately a different direction from {@link #entriesAfter}, which the NDJSON export
     * uses. An export consumer resumes forward from where it stopped; a person opening the audit
     * page wants what happened most recently. Same rows, same typed shape, opposite ends.
     */
    @Requirements({"GW_AUDIT_0008"})
    public List<AuditEntry> entriesBefore(long before, int limit) {
        return entriesBefore(before, limit, null);
    }

    /**
     * {@link #entriesBefore(long, int)} narrowed to the entries recorded against one marketplace
     * name, or not narrowed when {@code marketplace} is null. The cursor is the same ledger sequence,
     * so paging continues within the narrowing.
     */
    @Requirements({"GW_AUDIT_0008"})
    public List<AuditEntry> entriesBefore(long before, int limit, String marketplace) {
        if (marketplace == null) {
            return jdbc.sql("SELECT * FROM fetch_log WHERE (:before = 0 OR id < :before) ORDER BY id DESC LIMIT :limit")
                    .param("before", before)
                    .param("limit", limit)
                    .query(FetchLogRepository::map)
                    .list();
        }
        // Its own statement rather than an "IS NULL OR" predicate, so the plan is always a walk of
        // idx_fetch_log_marketplace and never a generic plan that cannot use it.
        return jdbc.sql("SELECT * FROM fetch_log WHERE marketplace = :marketplace AND id < :before"
                        + " ORDER BY id DESC LIMIT :limit")
                .param("marketplace", marketplace)
                .param("before", before == 0 ? Long.MAX_VALUE : before)
                .param("limit", limit)
                .query(FetchLogRepository::map)
                .list();
    }

    /** Below this many rows the ledger is counted exactly; from it up, the planner's estimate is used. */
    static final long EXACT_COUNT_BELOW = 100_000;

    /**
     * How many entries the ledger holds (GW_AUDIT_0008), for a reader who must not take a page for
     * the whole. Exact while the table is small, where a count is cheap — and always before the
     * first analyse, when the estimate is -1 and would print 0 beside a page of rows. From {@link
     * #EXACT_COUNT_BELOW} up it is the planner's estimate, flagged as one, for the reason {@link
     * #approximateDepth} gives.
     */
    @Requirements({"GW_AUDIT_0008"})
    public LedgerSize size() {
        long estimate = jdbc.sql("SELECT reltuples::BIGINT FROM pg_class WHERE oid = 'fetch_log'::regclass")
                .query(Long.class)
                .optional()
                .orElse(-1L);
        return LedgerSize.of(
                estimate,
                () -> jdbc.sql("SELECT COUNT(*) FROM fetch_log")
                        .query(Long.class)
                        .single());
    }

    /** The ledger's entry count, and whether it is the planner's estimate rather than a count. */
    public record LedgerSize(long total, boolean estimate) {

        /** The estimate from {@link #EXACT_COUNT_BELOW} up; below it, or never analysed (-1), the count. */
        public static LedgerSize of(long estimate, LongSupplier exactCount) {
            return estimate >= EXACT_COUNT_BELOW
                    ? new LedgerSize(estimate, true)
                    : new LedgerSize(exactCount.getAsLong(), false);
        }
    }

    /**
     * The ledger's entries of one actor kind (GW_AUDIT_0007). An indexable predicate on a typed column,
     * with no string parsing of {@code principal} and no join to {@code access_tokens} — which is
     * the whole reason the column is denormalised: a row must still say what it meant after the
     * credential it names has been revoked and its row deleted.
     */
    public List<Map<String, Object>> listByActorType(ActorType actorType) {
        return jdbc.sql("SELECT * FROM fetch_log WHERE actor_type = :actorType::fetch_log_actor_type ORDER BY id")
                .param("actorType", actorType.value())
                .query()
                .listOfRows();
    }

    /**
     * Every identity that has received one commit's content, through the git facade or over MCP, with
     * how often and when it last did (GW_VETTING_0016) — the blast-radius report of ARCHITECTURE.md §5, answered from the ledger
     * the gateway has been keeping all along rather than from anything new.
     *
     * <p>Only deliveries count: {@code upload-pack}, and over MCP {@code mcp-load} and {@code mcp-read},
     * which hand over a skill's files, and {@code mcp-list} and {@code mcp-get}, which hand over its
     * frontmatter. A host puts a skill's {@code description} into the model's context from the listing
     * alone, so a violation in the frontmatter reached every client that listed it. So does a listing
     * of a skill's root directory, which describes its {@code SKILL.md} from that frontmatter. A ref
     * advertisement ({@code info-refs}) and any other directory listing carry no content; counting them
     * would name identities that never received any and bury the ones that did.
     *
     * <p>{@code fetches} counts deliveries: one per pack over git, one per listing, entry or file over
     * MCP, so the two are not comparable figure for figure.
     *
     * <p>This names principals, not teams: the gateway knows who authenticated, and mapping a
     * principal to a team is the identity provider's knowledge, not the ledger's. Direct
     * per-team notification is a follow-on; what exists today is the list an operator acts on.
     */
    @Requirements({"GW_AUTH_0056"})
    public List<Fetcher> fetchersOf(long marketplaceId, String sha) {
        // Bound to the marketplace (GW_AUTH_0056): one commit served by two marketplaces reached two
        // audiences, and this report is read by one marketplace's approver.
        return jdbc.sql("SELECT principal, COUNT(*) AS fetches, MAX(ts) AS last_fetch FROM fetch_log"
                        + " WHERE (marketplace_id = :marketplaceId AND sha = :sha"
                        + " OR event = 'upload-pack' AND sha IN (SELECT catalog_sha FROM catalog_constituents"
                        + " WHERE marketplace_id = :marketplaceId AND sha = :sha))"
                        + " AND (event = 'upload-pack' OR " + mcpDelivery("fetch_log") + ")"
                        + " AND principal IS NOT NULL GROUP BY principal ORDER BY MAX(ts) DESC")
                .param("marketplaceId", marketplaceId)
                .param("sha", sha)
                .query((rs, rowNum) -> new Fetcher(
                        rs.getString("principal"), rs.getLong("fetches"), Timestamps.instant(rs, "last_fetch")))
                .list();
    }

    /**
     * The MCP entries that delivered a commit's content to their identity: a listing, an entry, a load,
     * a file read, or a listing of a skill's root directory ({@code path=.}), which describes its
     * {@code SKILL.md}. Shared by the revocation report and the trim that keeps what it reads.
     */
    private static String mcpDelivery(String alias) {
        return ("(%1$s.event IN ('mcp-list', 'mcp-get', 'mcp-load', 'mcp-read')"
                        + " OR (%1$s.event = 'mcp-directory' AND %1$s.detail LIKE '%% path=.'))")
                .formatted(alias);
    }

    /** One identity that received a snapshot's content through the facade. */
    @Schema(description = "An identity that received a snapshot's content, through the git facade or over MCP")
    public record Fetcher(
            @Schema(description = "Authenticated identity that fetched it")
            String principal,

            @Schema(
                    description = "How many times it received this commit's content: packs over git, listings,"
                            + " entries and files over MCP")
            long fetches,

            @Schema(description = "The most recent of those fetches")
            Instant lastFetch) {}

    /**
     * The adoption report's per-snapshot rows (GW_OBSERVABILITY_0001): content-transferring fetches since the
     * window start, grouped by (marketplace, sha). Only {@code upload-pack} entries count, for the
     * same reason {@link #fetchersOf(long, String)} gives: a ref advertisement is not a delivery.
     */
    public List<ShaAdoption> adoptionSince(Instant since) {
        return jdbc.sql("SELECT marketplace, sha, COUNT(*) AS fetches, COUNT(DISTINCT principal) AS identities,"
                        + " MAX(ts) AS last_fetch FROM fetch_log"
                        + " WHERE event = 'upload-pack' AND sha IS NOT NULL AND ts >= :since"
                        + " GROUP BY marketplace, sha ORDER BY marketplace, MAX(ts) DESC")
                .param("since", since.atOffset(ZoneOffset.UTC))
                .query((rs, rowNum) -> new ShaAdoption(
                        rs.getString("marketplace"),
                        rs.getString("sha"),
                        rs.getLong("fetches"),
                        rs.getLong("identities"),
                        Timestamps.instant(rs, "last_fetch")))
                .list();
    }

    /**
     * Skill loads over MCP since the window start (GW_OBSERVABILITY_0010): the {@code mcp-load} entries,
     * grouped by marketplace and the skill the entry's detail names. It selects no identity column, so
     * nothing built on it can break loads down by who read.
     */
    @Requirements({"GW_OBSERVABILITY_0010"})
    public List<SkillLoads> mcpLoadsSince(Instant since) {
        return jdbc.sql("SELECT marketplace, substring(detail from '^skill=(.*) path=') AS skill,"
                        + " COUNT(*) AS loads, MAX(ts) AS last_load FROM fetch_log"
                        + " WHERE event = 'mcp-load' AND ts >= :since AND detail ~ '^skill=.* path='"
                        + " GROUP BY marketplace, substring(detail from '^skill=(.*) path=')"
                        + " ORDER BY marketplace, COUNT(*) DESC, 2")
                .param("since", since.atOffset(ZoneOffset.UTC))
                .query((rs, rowNum) -> new SkillLoads(
                        rs.getString("marketplace"),
                        rs.getString("skill"),
                        rs.getLong("loads"),
                        Timestamps.instant(rs, "last_load")))
                .list();
    }

    /** One skill's {@code mcp-load} entries in a window; {@code skill} is {@code <plugin>/<skill>} or {@code <skill>}. */
    @Schema(name = "SkillLoads", description = "One skill's loads over MCP in a window")
    public record SkillLoads(String marketplace, String skill, long loads, Instant lastLoad) {}

    /**
     * The same window aggregated per marketplace (GW_OBSERVABILITY_0001). Its own query rather than a sum over
     * {@link #adoptionSince(Instant)}: an identity that fetched two SHAs of one marketplace is one
     * identity, which no summation over per-SHA rows can know.
     */
    public List<MarketplaceFetches> marketplaceAdoptionSince(Instant since) {
        return jdbc.sql("SELECT marketplace, COUNT(*) AS fetches, COUNT(DISTINCT principal) AS identities,"
                        + " MAX(ts) AS last_fetch FROM fetch_log"
                        + " WHERE event = 'upload-pack' AND sha IS NOT NULL AND ts >= :since"
                        + " GROUP BY marketplace ORDER BY marketplace")
                .param("since", since.atOffset(ZoneOffset.UTC))
                .query((rs, rowNum) -> new MarketplaceFetches(
                        rs.getString("marketplace"),
                        rs.getLong("fetches"),
                        rs.getLong("identities"),
                        Timestamps.instant(rs, "last_fetch")))
                .list();
    }

    /**
     * Each identity's most recent content-transferring fetch per marketplace (GW_OBSERVABILITY_0002) — the row
     * staleness compares against the served tip. Window-free on purpose: staleness is a property
     * of an identity's latest state, not of a reporting period.
     */
    public List<LatestFetch> latestFetchPerIdentity() {
        return jdbc.sql("SELECT DISTINCT ON (principal, marketplace) principal, marketplace, sha, ts"
                        + " FROM fetch_log"
                        + " WHERE event = 'upload-pack' AND principal IS NOT NULL AND sha IS NOT NULL"
                        + " ORDER BY principal, marketplace, id DESC")
                .query((rs, rowNum) -> new LatestFetch(
                        rs.getString("principal"),
                        rs.getString("marketplace"),
                        rs.getString("sha"),
                        Timestamps.instant(rs, "ts")))
                .list();
    }

    /**
     * Every (marketplace, sha) the ledger records a content-transferring fetch of, with the first
     * and most recent such fetch (GW_OBSERVABILITY_0006). Window-free: the set is bounded by how
     * often the estate approves, and a recall answer must not lose the oldest deliveries.
     */
    @Requirements({"GW_OBSERVABILITY_0006"})
    public List<ShaDelivery> deliveriesPerSha() {
        return jdbc.sql("SELECT marketplace, sha, MIN(ts) AS first_fetch, MAX(ts) AS last_fetch FROM fetch_log"
                        + " WHERE event = 'upload-pack' AND sha IS NOT NULL"
                        + " GROUP BY marketplace, sha ORDER BY marketplace, MIN(ts)")
                .query((rs, rowNum) -> new ShaDelivery(
                        rs.getString("marketplace"),
                        rs.getString("sha"),
                        Timestamps.instant(rs, "first_fetch"),
                        Timestamps.instant(rs, "last_fetch")))
                .list();
    }

    /** One (marketplace, sha)'s first and most recent content-transferring fetch. */
    public record ShaDelivery(String marketplace, String sha, Instant firstFetch, Instant lastFetch) {}

    /** One (marketplace, sha) adoption aggregate over the report window. */
    public record ShaAdoption(String marketplace, String sha, long fetches, long identities, Instant lastFetch) {}

    /** One marketplace's adoption aggregate over the report window. */
    public record MarketplaceFetches(String marketplace, long fetches, long identities, Instant lastFetch) {}

    /** One identity's most recent content-transferring fetch of one marketplace. */
    public record LatestFetch(String principal, String marketplace, String sha, Instant lastFetch) {}

    /**
     * The page of ledger entries an export consumer sees next: everything after its cursor, in
     * ledger order, bounded by {@code limit} (GW_AUDIT_0003, GW_AUDIT_0004).
     *
     * <p>{@code cutoff} excludes entries younger than the commit-settling lag. {@code id} comes
     * from a {@code BIGSERIAL}, which is assigned before commit, so without the cutoff a reader
     * could advance past a concurrently-inserted lower id and never see it again.
     */
    /** Sequence and time can disagree, so nothing past an unsettled entry is handed out: it would be skipped. */
    private static final String BELOW_UNSETTLED = " AND id < COALESCE((SELECT MIN(id) FROM fetch_log"
            + " WHERE id > :cursor AND ts > :cutoff), 9223372036854775807)";

    public List<AuditEntry> entriesAfter(long cursor, Instant cutoff, int limit) {
        return jdbc.sql("SELECT * FROM fetch_log WHERE id > :cursor AND ts <= :cutoff" + BELOW_UNSETTLED
                        + " ORDER BY id LIMIT :limit")
                .param("cursor", cursor)
                .param("cutoff", cutoff.atOffset(ZoneOffset.UTC))
                .param("limit", limit)
                .query(FetchLogRepository::map)
                .list();
    }

    /**
     * The sequence a reader would reach after consuming at most {@code limit} entries past
     * {@code cursor} — the resume cursor, known before a single entry has been streamed. Returns
     * {@code cursor} unchanged when nothing is available.
     */
    public long cursorAfter(long cursor, Instant cutoff, int limit) {
        return jdbc.sql("SELECT COALESCE(MAX(id), :cursor) FROM (SELECT id FROM fetch_log"
                        + " WHERE id > :cursor AND ts <= :cutoff" + BELOW_UNSETTLED
                        + " ORDER BY id LIMIT :limit) page")
                .param("cursor", cursor)
                .param("cutoff", cutoff.atOffset(ZoneOffset.UTC))
                .param("limit", limit)
                .query(Long.class)
                .single();
    }

    /**
     * A sequence at or below which every entry is committed or never will be, or empty when a writer
     * held on too long to tell. A sequence is taken before its transaction commits, so a reader that
     * moved past an uncommitted one would never see it: the share lock waits those writers out.
     */
    public OptionalLong settledMaxId() {
        try {
            return OptionalLong.of(transaction.execute(status -> {
                jdbc.sql("SET LOCAL lock_timeout = '2s'").update();
                jdbc.sql("LOCK TABLE fetch_log IN SHARE MODE").update();
                return maxId();
            }));
        } catch (DataAccessException busy) {
            return OptionalLong.empty();
        }
    }

    /** Highest ledger sequence written so far; 0 when the ledger is empty. */
    public long maxId() {
        return jdbc.sql("SELECT COALESCE(MAX(id), 0) FROM fetch_log")
                .query(Long.class)
                .single();
    }

    /** One ledger entry as exported: the ledger sequence is the consumer's de-duplication key. */
    @Schema(description = "One append-only audit ledger entry")
    public record AuditEntry(
            @Schema(description = "Ledger sequence; the export cursor and de-duplication key")
            long id,

            @Schema(description = "When the entry was appended, ISO-8601")
            String ts,

            @Schema(description = "Client address for a facade fetch, or 'admin' for an administrative action")
            String source,

            @Schema(description = "Authenticated identity, when there was one")
            String principal,

            @Schema(description = "Marketplace the entry concerns, or '-'")
            String marketplace,

            @Schema(
                    description = "Id of the marketplace the entry concerns, or null when it concerns none."
                            + " Tells apart two marketplaces that held the same name (GW_AUDIT_0009)")
            Long marketplaceId,

            @Schema(description = "What happened") String event,

            @Schema(
                    description =
                            "For a fetch, the advertised ref the entry concerns (GW_FACADE_0018); null when unknown")
            String ref,

            @Schema(description = "Commit SHA, when the entry concerns one")
            String sha,

            @Schema(description = "Free-text qualifier, such as the reason given for a vetting override")
            String detail,

            @Schema(description = "Id of the token that authenticated a facade entry, or null (GW_AUTH_0009)")
            Long tokenId) {}

    private static AuditEntry map(ResultSet rs, int rowNum) throws SQLException {
        return new AuditEntry(
                rs.getLong("id"),
                // Rendered here rather than as a java.time value: the exported line is serialized by
                // a plain ObjectMapper, and ISO-8601 text is what a SIEM ingests anyway.
                String.valueOf(Timestamps.instant(rs, "ts")),
                rs.getString("source"),
                rs.getString("principal"),
                rs.getString("marketplace"),
                nullableLong(rs, "marketplace_id"),
                rs.getString("event"),
                rs.getString("ref"),
                rs.getString("sha"),
                rs.getString("detail"),
                tokenId(rs));
    }

    private static Long tokenId(ResultSet rs) throws SQLException {
        return nullableLong(rs, "token_id");
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    public record FetchRecord(long id, Instant ts, String source, String principal, String marketplace, String event) {}

    /**
     * The ledger events a retention trim may remove (GW_RETENTION_0010).
     *
     * <p>An <b>allowlist</b>, not a denylist, and the asymmetry is the whole reason: a ledger event
     * kind added later and forgotten here grows the table, while one forgotten from a denylist
     * deletes evidence. These are the reads the gateway served, over git and over MCP (ADR 0026) —
     * the rows that exist in their millions because every client poll writes one — and everything
     * else in this table, MCP settings changes included, is the
     * administrative and publication record, which is the compliance-bearing half and also the
     * small one, so exempting all of it costs nothing.
     *
     * <p>Deliberately matched on {@code event} rather than on {@code source}: {@code source} holds
     * the client address on a facade entry and the literal {@code admin} only on an administrative
     * one, so it is an IP most of the time and cannot carry this decision.
     */
    public static final Set<String> TRIMMABLE_EVENTS =
            Set.of("info-refs", "upload-pack", "mcp-list", "mcp-get", "mcp-load", "mcp-read", "mcp-directory");

    /**
     * Rows in the ledger, from the planner's estimate rather than a count (GW_OBSERVABILITY_0003).
     *
     * <p>A gauge is read on every scrape, and this table is the one that gets large — {@code
     * count(*)} on it is a sequential scan of the thing the gauge exists to warn about, which would
     * make watching the problem part of the problem. The estimate is maintained by autovacuum and
     * is approximate by design; for a number an operator watches trend upward, approximate is the
     * right precision. Falls back to zero before the table has ever been analysed.
     */
    @Requirements({"GW_OBSERVABILITY_0003"})
    public long approximateDepth() {
        Long estimate = jdbc.sql("SELECT reltuples::BIGINT FROM pg_class WHERE oid = 'fetch_log'::regclass")
                .query(Long.class)
                .optional()
                .orElse(0L);
        return estimate < 0 ? 0 : estimate;
    }

    /**
     * The timestamp of the oldest entry at or above {@code position} — the oldest thing no export
     * sink has taken yet (GW_OBSERVABILITY_0003). Empty when everything has been exported.
     */
    @Requirements({"GW_OBSERVABILITY_0003"})
    public Optional<Instant> oldestAbove(long position) {
        return jdbc.sql("SELECT MIN(ts) FROM fetch_log WHERE id > :position")
                .param("position", position)
                .query(Instant.class)
                .optional();
    }

    /**
     * Removes one chunk of trimmable ledger entries (GW_RETENTION_0009): oldest first, only the
     * admitted events, only past the cutoff, and only at or below the watermark an enabled export
     * sink has already read to.
     *
     * <p>Both bounds are load-bearing and neither is sufficient alone. The cutoff is the operator's
     * retention policy; the watermark is the gateway's only evidence that some other system now
     * holds the entry, which is what makes this the one deletion here that destroys no record.
     *
     * <p>Chunked so the enclosing pass can stop between chunks and resume on the next one: this
     * shares a lease with compaction, and the first run against a ledger years deep must not hold
     * it until it finishes.
     *
     * <p>Each identity's latest pack send and latest MCP delivery of a commit stay (GW_RETENTION_0012):
     * {@link #latestFetchPerIdentity()} and {@link #fetchersOf(long, String)} read them, so taking one
     * would drop the identity from the staleness report or from the report of a revoked commit.
     */
    @Requirements({"GW_RETENTION_0009", "GW_RETENTION_0010", "GW_RETENTION_0012"})
    public int trimChunk(Instant cutoff, long watermark, int limit) {
        return jdbc.sql("DELETE FROM fetch_log WHERE id IN ("
                        + " SELECT f.id FROM fetch_log f"
                        + "  WHERE f.event = ANY(:events) AND f.ts < :cutoff AND f.id <= :watermark"
                        + "   AND (f.principal IS NULL OR f.sha IS NULL"
                        + "    OR (f.event <> 'upload-pack' AND NOT " + mcpDelivery("f") + ")"
                        + "    OR (f.event = 'upload-pack' AND EXISTS (SELECT 1 FROM fetch_log n"
                        + "     WHERE n.event = 'upload-pack' AND n.principal = f.principal"
                        + "     AND n.marketplace = f.marketplace AND n.sha = f.sha AND n.id > f.id"
                        + "     AND n.marketplace_id IS NOT DISTINCT FROM f.marketplace_id))"
                        + "    OR (" + mcpDelivery("f") + " AND EXISTS (SELECT 1 FROM fetch_log n"
                        + "     WHERE " + mcpDelivery("n")
                        + "     AND n.principal = f.principal AND n.marketplace = f.marketplace"
                        + "     AND n.sha = f.sha AND n.id > f.id"
                        + "     AND n.marketplace_id IS NOT DISTINCT FROM f.marketplace_id)))"
                        + "  ORDER BY f.id LIMIT :limit)")
                .param("events", TRIMMABLE_EVENTS.toArray(String[]::new))
                .param("cutoff", OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC))
                .param("watermark", watermark)
                .param("limit", limit)
                .update();
    }
}
