package dev.skillsgateway.server.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class WebhookDeliveryRepository {

    private final JdbcClient jdbc;

    public WebhookDeliveryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public WebhookDelivery enqueue(long subscriberId, String event, String payload) {
        OffsetDateTime now = OffsetDateTime.now();
        return jdbc.sql("INSERT INTO webhook_deliveries"
                        + " (subscriber_id, event, payload, state, attempts, next_attempt_at, created_at, updated_at)"
                        + " VALUES (:subscriberId, :event, :payload, 'pending', 0, :now, :now, :now) RETURNING *")
                .param("subscriberId", subscriberId)
                .param("event", event)
                .param("payload", payload)
                .param("now", now)
                .query(WebhookDelivery.class)
                .single();
    }

    /** As {@link #enqueue}, for an audit batch of the entries after {@code after}. */
    public WebhookDelivery enqueueAuditBatch(long subscriberId, String event, String payload, long after) {
        WebhookDelivery delivery = enqueue(subscriberId, event, payload);
        jdbc.sql("UPDATE webhook_deliveries SET audit_after = :after WHERE id = :id")
                .param("after", after)
                .param("id", delivery.id())
                .update();
        return delivery;
    }

    /**
     * Gives each failed audit batch of a subscriber that was last tried before {@code cutoff} one more
     * attempt, and returns how many. The attempt count stays, so one failure marks it failed again.
     */
    public int retryFailedAuditBatches(long subscriberId, Instant cutoff) {
        return jdbc.sql("UPDATE webhook_deliveries SET state = 'pending', next_attempt_at = :now, updated_at = :now"
                        + " WHERE subscriber_id = :subscriberId AND state = 'failed' AND audit_after IS NOT NULL"
                        + " AND updated_at < :cutoff")
                .param("subscriberId", subscriberId)
                .param("cutoff", cutoff.atOffset(ZoneOffset.UTC))
                .param("now", OffsetDateTime.now())
                .update();
    }

    /** Whether an audit batch of this subscriber has had an attempt fail and is still not delivered. */
    public boolean hasUndeliveredAttemptedAuditBatch(long subscriberId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM webhook_deliveries WHERE subscriber_id = :subscriberId"
                        + " AND audit_after IS NOT NULL AND state <> 'delivered' AND attempts > 0)")
                .param("subscriberId", subscriberId)
                .query(Boolean.class)
                .single();
    }

    /** Ids of deliveries whose next attempt is due; claiming them is a separate atomic step. */
    public List<Long> dueIds(int limit) {
        return jdbc.sql("SELECT id FROM webhook_deliveries WHERE state = 'pending' AND next_attempt_at <= :now"
                        + " ORDER BY next_attempt_at LIMIT :limit")
                .param("now", OffsetDateTime.now())
                .param("limit", limit)
                .query(Long.class)
                .list();
    }

    /**
     * Atomically takes ownership of a due delivery by pushing its next attempt out by the lease:
     * a concurrent dispatcher's conditional update then matches no row and it moves on.
     */
    public Optional<WebhookDelivery> claim(long id, Instant leaseUntil) {
        return jdbc.sql("UPDATE webhook_deliveries SET next_attempt_at = :lease, updated_at = :now"
                        + " WHERE id = :id AND state = 'pending' AND next_attempt_at <= :now RETURNING *")
                .param("lease", leaseUntil.atOffset(ZoneOffset.UTC))
                .param("now", OffsetDateTime.now())
                .param("id", id)
                .query(WebhookDelivery.class)
                .optional();
    }

    public void markDelivered(long id, int attempts, int status) {
        jdbc.sql("UPDATE webhook_deliveries SET state = 'delivered', attempts = :attempts,"
                        + " last_status = :status, last_error = NULL, updated_at = :now WHERE id = :id")
                .param("attempts", attempts)
                .param("status", status)
                .param("now", OffsetDateTime.now())
                .param("id", id)
                .update();
    }

    public void markRetry(long id, int attempts, Instant nextAttemptAt, Integer status, String error) {
        jdbc.sql("UPDATE webhook_deliveries SET state = 'pending', attempts = :attempts,"
                        + " next_attempt_at = :next, last_status = :status, last_error = :error,"
                        + " updated_at = :now WHERE id = :id")
                .param("attempts", attempts)
                .param("next", nextAttemptAt.atOffset(ZoneOffset.UTC))
                .param("status", status)
                .param("error", error)
                .param("now", OffsetDateTime.now())
                .param("id", id)
                .update();
    }

    public void markFailed(long id, int attempts, Integer status, String error) {
        jdbc.sql("UPDATE webhook_deliveries SET state = 'failed', attempts = :attempts,"
                        + " last_status = :status, last_error = :error, updated_at = :now WHERE id = :id")
                .param("attempts", attempts)
                .param("status", status)
                .param("error", error)
                .param("now", OffsetDateTime.now())
                .param("id", id)
                .update();
    }

    public Optional<WebhookDelivery> findById(long id) {
        return jdbc.sql("SELECT * FROM webhook_deliveries WHERE id = :id")
                .param("id", id)
                .query(WebhookDelivery.class)
                .optional();
    }

    public List<WebhookDelivery> listRecent(int limit) {
        return jdbc.sql("SELECT * FROM webhook_deliveries ORDER BY id DESC LIMIT :limit")
                .param("limit", limit)
                .query(WebhookDelivery.class)
                .list();
    }

    public List<WebhookDelivery> listBySubscriber(long subscriberId) {
        return jdbc.sql("SELECT * FROM webhook_deliveries WHERE subscriber_id = :subscriberId ORDER BY id")
                .param("subscriberId", subscriberId)
                .query(WebhookDelivery.class)
                .list();
    }

    /**
     * Deletes up to {@code limit} delivered or failed deliveries last touched before {@code cutoff};
     * a pending delivery is never selected, whatever its age.
     */
    public int deleteSettledBefore(Instant cutoff, int limit) {
        return jdbc.sql("DELETE FROM webhook_deliveries WHERE id IN (SELECT id FROM webhook_deliveries"
                        // A failed audit batch is what keeps the ledger trim behind it.
                        + " WHERE (state = 'delivered' OR (state = 'failed' AND audit_after IS NULL))"
                        + " AND updated_at < :cutoff ORDER BY id LIMIT :limit)")
                .param("cutoff", cutoff.atOffset(ZoneOffset.UTC))
                .param("limit", limit)
                .update();
    }
}
