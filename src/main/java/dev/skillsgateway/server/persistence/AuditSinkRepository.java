package dev.skillsgateway.server.persistence;

import io.github.reqstool.annotations.Requirements;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AuditSinkRepository {

    private final JdbcClient jdbc;

    public AuditSinkRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Requirements({"GW_FACADE_0009"})
    public AuditSink create(String name, String kind, long subscriberId, long cursorPosition, int batchSize) {
        OffsetDateTime now = OffsetDateTime.now();
        return jdbc.sql("INSERT INTO audit_sinks"
                        + " (name, kind, subscriber_id, cursor_position, exported_position, batch_size, enabled, created_at, updated_at)"
                        + " VALUES (:name, :kind::audit_sink_kind, :subscriberId, :cursor, :cursor, :batchSize, TRUE, :now, :now)"
                        + " RETURNING *")
                .param("name", name)
                .param("kind", kind)
                .param("subscriberId", subscriberId)
                .param("cursor", cursorPosition)
                .param("batchSize", batchSize)
                .param("now", now)
                .query(AuditSink.class)
                .single();
    }

    public List<AuditSink> list() {
        return jdbc.sql("SELECT * FROM audit_sinks ORDER BY id")
                .query(AuditSink.class)
                .list();
    }

    /**
     * The lowest export position any enabled sink holds, and the sink that holds it
     * (GW_RETENTION_0009) — the bound on what the ledger trim may remove.
     *
     * <p>Empty means <em>no enabled sink exists</em>, which is not the same fact as a sink sitting
     * at position zero. Both stop the trim, for different reasons: one because nothing consumes the
     * ledger at all, the other because the consumer has taken nothing yet. Collapsing them would
     * leave an operator unable to tell "I have not registered a destination" from "my destination
     * is stuck", so they stay distinct all the way out to the log line.
     */
    public Optional<Watermark> lowestEnabledCursor() {
        return jdbc.sql("SELECT s.name, LEAST(s.cursor_position, s.exported_position, COALESCE("
                        + " (SELECT MIN(d.audit_after) FROM webhook_deliveries d"
                        + "   WHERE d.subscriber_id = s.subscriber_id AND d.state <> 'delivered'),"
                        + " s.cursor_position)) AS position FROM audit_sinks s WHERE s.enabled"
                        + " ORDER BY position, s.id LIMIT 1")
                .query((rs, rowNum) -> new Watermark(rs.getString("name"), rs.getLong("position")))
                .optional();
    }

    /** The slowest enabled consumer: how far it has read, and which one it is. */
    public record Watermark(String sink, long position) {}

    public List<AuditSink> listEnabled() {
        return jdbc.sql("SELECT * FROM audit_sinks WHERE enabled ORDER BY id")
                .query(AuditSink.class)
                .list();
    }

    public Optional<AuditSink> findById(long id) {
        return jdbc.sql("SELECT * FROM audit_sinks WHERE id = :id")
                .param("id", id)
                .query(AuditSink.class)
                .optional();
    }

    /** The sink a webhook subscriber is the delivery channel of, if it is one. */
    public Optional<AuditSink> findBySubscriberId(long subscriberId) {
        return jdbc.sql("SELECT * FROM audit_sinks WHERE subscriber_id = :subscriberId")
                .param("subscriberId", subscriberId)
                .query(AuditSink.class)
                .optional();
    }

    public Optional<AuditSink> findByName(String name) {
        return jdbc.sql("SELECT * FROM audit_sinks WHERE name = :name")
                .param("name", name)
                .query(AuditSink.class)
                .optional();
    }

    /**
     * Advances the cursor only if it is still where the caller read it. The export path uses this
     * one, because its write is a <em>consequence</em> of a value it read: an unconditional write
     * there overwrites whatever happened in between, and what happens in between is an operator's
     * replay rewind (GW_AUDIT_0005), silently undone by the next export pass while the replay
     * reports success and delivers nothing.
     *
     * <p>It does not deduplicate a delivery. Two exporters that both read {@code expected} have
     * both enqueued the same batch before either writes; the sweep lease is what stops there being
     * two exporters. This stops the cursor being <em>clobbered</em>, which is a different and
     * smaller claim.
     */
    public Optional<AuditSink> advanceCursor(long id, long cursorPosition, long expected) {
        return jdbc.sql("UPDATE audit_sinks SET cursor_position = :cursor, updated_at = :now,"
                        // Stays behind a skip until a replay has gone back over it.
                        + " exported_position = CASE WHEN exported_position >= :expected THEN :cursor"
                        + "   ELSE exported_position END"
                        + " WHERE id = :id AND cursor_position = :expected RETURNING *")
                .param("cursor", cursorPosition)
                .param("now", OffsetDateTime.now())
                .param("id", id)
                .param("expected", expected)
                .query(AuditSink.class)
                .optional();
    }

    /**
     * Moves the sink's cursor unconditionally. This is the replay rewind (GW_AUDIT_0005), where
     * overriding the current value <em>is</em> the operation, so there is nothing to compare
     * against. Advancing after an export goes through {@link #advanceCursor(long, long, long)}.
     */
    public Optional<AuditSink> updateCursor(long id, long cursorPosition) {
        // A rewind sends again what it passes, so the batches that failed past it no longer count; a
        // skip forward was sent nowhere, so the exported position does not follow it.
        jdbc.sql("DELETE FROM webhook_deliveries WHERE state = 'failed' AND audit_after >= :cursor"
                        + " AND subscriber_id = (SELECT subscriber_id FROM audit_sinks WHERE id = :id)")
                .param("cursor", cursorPosition)
                .param("id", id)
                .update();
        return jdbc.sql("UPDATE audit_sinks SET cursor_position = :cursor, updated_at = :now,"
                        + " exported_position = LEAST(exported_position, :cursor)"
                        + " WHERE id = :id RETURNING *")
                .param("cursor", cursorPosition)
                .param("now", OffsetDateTime.now())
                .param("id", id)
                .query(AuditSink.class)
                .optional();
    }

    /** Converges a sink's batch size to a declared state (GW_ESTATE_0004); the cursor is never touched here. */
    public Optional<AuditSink> updateBatchSize(long id, int batchSize) {
        return jdbc.sql("UPDATE audit_sinks SET batch_size = :batchSize, updated_at = :now"
                        + " WHERE id = :id RETURNING *")
                .param("batchSize", batchSize)
                .param("now", OffsetDateTime.now())
                .param("id", id)
                .query(AuditSink.class)
                .optional();
    }

    public boolean delete(long id) {
        return jdbc.sql("DELETE FROM audit_sinks WHERE id = :id")
                        .param("id", id)
                        .update()
                > 0;
    }
}
