package dev.skillsgateway.server.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class WebhookSubscriberRepository {

    private final JdbcClient jdbc;

    public WebhookSubscriberRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Records the machine credential that registered the subscriber. */
    public void attribute(long id, long tokenId) {
        jdbc.sql("UPDATE webhook_subscribers SET created_by_token = :token WHERE id = :id")
                .param("token", tokenId)
                .param("id", id)
                .update();
    }

    /** As {@link #attribute}, for the delivery channel of an audit sink. */
    public void attributeSink(long sinkId, long tokenId) {
        jdbc.sql("UPDATE webhook_subscribers SET created_by_token = :token"
                        + " WHERE id = (SELECT subscriber_id FROM audit_sinks WHERE id = :sink)")
                .param("token", tokenId)
                .param("sink", sinkId)
                .update();
    }

    /** Disables what a credential registered, and returns their names. */
    public List<String> disableRegisteredBy(long tokenId) {
        return jdbc.sql("UPDATE webhook_subscribers SET enabled = FALSE"
                        + " WHERE created_by_token = :token AND enabled RETURNING name")
                .param("token", tokenId)
                .query(String.class)
                .list();
    }

    public WebhookSubscriber create(String name, String url, String secret, List<String> events) {
        return jdbc.sql("INSERT INTO webhook_subscribers (name, url, secret, events, enabled, created_at)"
                        + " VALUES (:name, :url, :secret, :events::text[], TRUE, :now) RETURNING *")
                .param("name", name)
                .param("url", url)
                .param("secret", secret)
                .param("events", SqlArrays.literal(events))
                .param("now", OffsetDateTime.now())
                .query(WebhookSubscriberRepository::map)
                .single();
    }

    public List<WebhookSubscriber> list() {
        return jdbc.sql("SELECT * FROM webhook_subscribers ORDER BY id")
                .query(WebhookSubscriberRepository::map)
                .list();
    }

    public List<WebhookSubscriber> listEnabled() {
        return jdbc.sql("SELECT * FROM webhook_subscribers WHERE enabled ORDER BY id")
                .query(WebhookSubscriberRepository::map)
                .list();
    }

    public Optional<WebhookSubscriber> findById(long id) {
        return jdbc.sql("SELECT * FROM webhook_subscribers WHERE id = :id")
                .param("id", id)
                .query(WebhookSubscriberRepository::map)
                .optional();
    }

    public Optional<WebhookSubscriber> findByName(String name) {
        return jdbc.sql("SELECT * FROM webhook_subscribers WHERE name = :name")
                .param("name", name)
                .query(WebhookSubscriberRepository::map)
                .optional();
    }

    /**
     * Converges a subscriber's target, secret and filter to a declared state (GW_ESTATE_0004). The caller
     * — the estate reconciler — has already diffed, so a call here is always a real change; the
     * secret value never appears anywhere but this parameter and the stored row.
     */
    public Optional<WebhookSubscriber> update(long id, String url, String secret, List<String> events) {
        return jdbc.sql("UPDATE webhook_subscribers SET url = :url, secret = :secret, events = :events::text[]"
                        + " WHERE id = :id RETURNING *")
                .param("url", url)
                .param("secret", secret)
                .param("events", SqlArrays.literal(events))
                .param("id", id)
                .query(WebhookSubscriberRepository::map)
                .optional();
    }

    public boolean delete(long id) {
        return jdbc.sql("DELETE FROM webhook_subscribers WHERE id = :id")
                        .param("id", id)
                        .update()
                > 0;
    }

    /** Explicit mapping because {@code events} is {@code TEXT[]}; the column is never NULL. */
    private static WebhookSubscriber map(ResultSet rs, int rowNum) throws SQLException {
        return new WebhookSubscriber(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("url"),
                rs.getString("secret"),
                SqlArrays.readOrEmpty(rs, "events"),
                rs.getBoolean("enabled"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
