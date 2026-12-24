package dev.skillsgateway.server.audit;

import dev.skillsgateway.server.admin.AdminAuditLogger;
import dev.skillsgateway.server.config.Json;
import dev.skillsgateway.server.config.SkillsGatewayProperties;
import dev.skillsgateway.server.persistence.AuditSink;
import dev.skillsgateway.server.persistence.AuditSinkRepository;
import dev.skillsgateway.server.persistence.FetchLogRepository;
import dev.skillsgateway.server.persistence.WebhookDelivery;
import dev.skillsgateway.server.persistence.WebhookDeliveryRepository;
import dev.skillsgateway.server.persistence.WebhookSubscriberRepository;
import dev.skillsgateway.server.webhook.TargetUrls;
import dev.skillsgateway.server.webhook.WebhookEvent;
import dev.skillsgateway.server.webhook.WebhookService;
import io.github.reqstool.annotations.Requirements;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Cursor-based export of the append-only ledger to registered sinks.
 *
 * <p>A sink owns nothing but its position in the ledger. A pass reads the entries after that
 * position, hands them to the lifecycle webhook delivery machinery as one signed delivery, and only
 * then advances the position — a crash in between re-sends the batch instead of skipping it, which
 * is exactly the at-least-once guarantee of GW_AUDIT_0004. Replay (GW_AUDIT_0005) is the same column written
 * backwards.
 */
@Service
public class AuditExportService {

    /** How long a failed batch rests before its next attempt. */
    private static final Duration FAILED_RETRY = Duration.ofHours(1);

    private static final Logger log = LoggerFactory.getLogger(AuditExportService.class);

    /** Rows held in memory at once while streaming; the requested page size may be far larger. */
    private static final int CHUNK_SIZE = 500;

    /** Exported payloads are plain text and numbers, so no java.time modules are involved. */
    private static final ObjectMapper MAPPER = Json.MAPPER;

    public static final Pattern SINK_NAME = Pattern.compile("^[a-z0-9][a-z0-9_-]*$");

    /** Audit export administration is not tied to a marketplace; the ledger column is NOT NULL. */
    private static final String NO_MARKETPLACE = "-";

    private final FetchLogRepository fetchLogRepository;
    private final AuditSinkRepository sinkRepository;
    private final WebhookDeliveryRepository deliveryRepository;
    private final WebhookSubscriberRepository subscriberRepository;
    private final WebhookService webhookService;
    private final AdminAuditLogger auditLogger;
    private final List<String> allowedUrlSchemes;
    private final SkillsGatewayProperties.AuditExport properties;
    private final TransactionTemplate transactions;

    public AuditExportService(
            FetchLogRepository fetchLogRepository,
            AuditSinkRepository sinkRepository,
            WebhookDeliveryRepository deliveryRepository,
            WebhookSubscriberRepository subscriberRepository,
            WebhookService webhookService,
            AdminAuditLogger auditLogger,
            SkillsGatewayProperties properties,
            PlatformTransactionManager transactionManager) {
        this.fetchLogRepository = fetchLogRepository;
        this.sinkRepository = sinkRepository;
        this.deliveryRepository = deliveryRepository;
        this.subscriberRepository = subscriberRepository;
        this.webhookService = webhookService;
        this.auditLogger = auditLogger;
        this.allowedUrlSchemes = properties.allowedUrlSchemes();
        this.properties = properties.auditExport();
        this.transactions = new TransactionTemplate(transactionManager);
    }

    /** A freshly created sink; the only time the signing secret of its channel is ever returned. */
    @Schema(description = "A newly registered audit export sink, with its show-once signing secret")
    public record CreatedSink(
            @Schema(description = "Sink id") long id,
            @Schema(description = "Sink name") String name,
            @Schema(description = "Sink kind") String kind,

            @Schema(description = "Target URL batches are POSTed to")
            String url,

            @Schema(description = "Ledger sequence the sink starts after")
            long cursorPosition,

            @Schema(description = "Maximum ledger entries per batch")
            int batchSize,

            @Schema(description = "Signing secret of the sink's delivery channel - shown exactly once")
            String secret,

            @Schema(description = "Creation time") Instant createdAt) {}

    /** One exported batch: what was sent, from where to where, and the ledger entries themselves. */
    @Schema(description = "Audit ledger export batch payload")
    public record AuditBatch(
            @Schema(description = "Always audit.export") String event,

            @Schema(description = "Sink the batch was produced for")
            String sink,

            @Schema(description = "Batch creation time, ISO-8601")
            String exportedAt,

            @Schema(description = "Ledger sequence the batch starts after")
            long fromCursor,

            @Schema(description = "Ledger sequence of the last entry in the batch")
            long toCursor,

            @Schema(description = "Number of entries in the batch")
            int count,

            @Schema(description = "The ledger entries, in ledger order")
            List<FetchLogRepository.AuditEntry> entries) {}

    /**
     * Registers a webhook sink: an ordinary webhook subscriber filtered to {@code audit.export} plus
     * the cursor row that points at it. Nothing about signing, retry, or delivery recording is
     * re-implemented here.
     */
    @Requirements({"GW_AUDIT_0004"})
    public CreatedSink createWebhookSink(String name, String url, long cursorPosition, int batchSize) {
        return createWebhookSink(name, url, cursorPosition, batchSize, null);
    }

    /**
     * As {@link #createWebhookSink(String, String, long, int)}, with an operator-supplied signing
     * secret when the caller is the estate reconciler (GW_ESTATE_0004); null generates one, as the API
     * always does.
     */
    @Requirements({"GW_AUDIT_0004"})
    public CreatedSink createWebhookSink(String name, String url, long cursorPosition, int batchSize, String secret) {
        WebhookService.CreatedSubscriber subscriber =
                webhookService.createSubscriber(name, url, List.of(WebhookEvent.AUDIT_EXPORT), secret);
        AuditSink sink =
                sinkRepository.create(name, AuditSink.WEBHOOK, subscriber.id(), Math.max(cursorPosition, 0), batchSize);
        return new CreatedSink(
                sink.id(),
                sink.name(),
                sink.kind(),
                subscriber.url(),
                sink.cursorPosition(),
                sink.batchSize(),
                subscriber.secret(),
                sink.createdAt());
    }

    /**
     * The one sink registration path (GW_AUDIT_0004, GW_ESTATE_0004): validates the name, the target URL scheme
     * against the allowlist and the cross-namespace duplicate (a sink's delivery channel is a
     * webhook subscriber, so the two name spaces are one), clamps the batch size, registers, and
     * appends the ledger entry with the acting identity — whether the caller is the audit API
     * (null secret, generated show-once) or the estate reconciler (operator-supplied secret).
     * Statuses match the API contract; a non-HTTP caller reports the reason instead.
     */
    @Requirements({"GW_AUDIT_0004"})
    public CreatedSink registerSink(
            String name, String url, Long after, Integer batchSize, String secret, String actor) {
        if (name == null || !SINK_NAME.matcher(name).matches()) {
            throw new ResponseStatusException(
                    HttpStatus.UNPROCESSABLE_CONTENT, "name must match " + SINK_NAME.pattern());
        }
        requireAllowlistedScheme(url);
        if (findSinkByName(name).isPresent() || channelNameTaken(name)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "sink '%s' already exists".formatted(name));
        }
        TargetUrls.requireNoUserinfo(url);
        requireWithinLedger(after == null ? 0 : after);
        int clampedBatchSize =
                Math.clamp(batchSize == null ? properties.batchSize() : batchSize, 1, properties.maxPageSize());
        CreatedSink created = createWebhookSink(name, url, after == null ? 0 : after, clampedBatchSize, secret);
        auditLogger.record(
                actor,
                NO_MARKETPLACE,
                "audit-sink-created",
                null,
                "id=%d name=%s host=%s after=%d"
                        .formatted(created.id(), name, TargetUrls.host(url), after == null ? 0 : after));
        return created;
    }

    /** Converges a sink's batch size to a declared value (GW_ESTATE_0004); the clamp matches creation. */
    public Optional<AuditSink> updateSinkBatchSize(long id, int batchSize) {
        return sinkRepository.updateBatchSize(id, Math.clamp(batchSize, 1, properties.maxPageSize()));
    }

    /** Fails closed, exactly like marketplace and webhook subscriber registration. */
    private void requireAllowlistedScheme(String url) {
        String scheme = null;
        if (url != null) {
            try {
                scheme = new URI(url).getScheme();
            } catch (URISyntaxException e) {
                scheme = null;
            }
        }
        if (scheme == null || !allowedUrlSchemes.contains(scheme.toLowerCase(Locale.ROOT))) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "url scheme must be one of %s".formatted(allowedUrlSchemes));
        }
    }

    public List<AuditSink> listSinks() {
        return sinkRepository.list();
    }

    public Optional<AuditSink> findSink(long id) {
        return sinkRepository.findById(id);
    }

    public Optional<AuditSink> findSinkByName(String name) {
        return sinkRepository.findByName(name);
    }

    /** A sink's delivery channel is a webhook subscriber, so the two name spaces are one. */
    public boolean channelNameTaken(String name) {
        return webhookService.findSubscriber(name).isPresent();
    }

    /** Target URL of a sink's delivery channel; never its secret. */
    public String sinkUrl(AuditSink sink) {
        return subscriberRepository
                .findById(sink.subscriberId())
                .map(subscriber -> subscriber.url())
                .orElse(null);
    }

    /**
     * The sink row, then its channel, in one transaction: the channel is RESTRICTed while the sink
     * exists (GW_WEBHOOK_0011), and neither may outlive the other.
     */
    @Requirements({"GW_WEBHOOK_0011"})
    public boolean deleteSink(long id) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            Optional<AuditSink> sink = sinkRepository.findById(id);
            if (sink.isEmpty()) {
                return false;
            }
            sinkRepository.delete(id);
            subscriberRepository.delete(sink.get().subscriberId());
            return true;
        }));
    }

    /**
     * Sets a sink's position; setting it back re-delivers everything after it on the next pass.
     * Replay is deliberately a cursor write rather than a separate delivery mode (GW_AUDIT_0005).
     */
    @Requirements({"GW_AUDIT_0005"})
    public Optional<AuditSink> resetCursor(long id, long cursorPosition) {
        requireWithinLedger(cursorPosition);
        return sinkRepository.updateCursor(id, Math.max(cursorPosition, 0));
    }

    /** Past the head, entries not yet written would be skipped, and the trim would take them as sent. */
    private void requireWithinLedger(long position) {
        if (position > ledgerHead()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "the position is past the ledger's head, %d".formatted(ledgerHead()));
        }
    }

    /** A sink as the ledger names it. */
    public String describe(long id) {
        return sinkRepository
                .findById(id)
                .map(sink -> "id=%d name=%s host=%s".formatted(id, sink.name(), TargetUrls.host(sinkUrl(sink))))
                .orElse("id=" + id);
    }

    /** Highest ledger sequence written so far — what a sink's cursor is compared against. */
    public long ledgerHead() {
        return fetchLogRepository.maxId();
    }

    /** Entries a pull consumer sees next, under the same settling cutoff the sinks use. */
    public List<FetchLogRepository.AuditEntry> entriesAfter(long cursor, int limit) {
        return fetchLogRepository.entriesAfter(cursor, cutoff(), limit);
    }

    /**
     * The sequence a pull consumer resumes from after this page — resolved before anything is
     * written so it can be announced in a response header rather than a trailer.
     */
    public long exportEndCursor(long after, int limit) {
        long settled = fetchLogRepository.settledMaxId().orElse(after);
        return Math.max(after, Math.min(settled, fetchLogRepository.cursorAfter(after, cutoff(), limit)));
    }

    /**
     * Streams the ledger entries in {@code (after, endCursor]} as newline-delimited JSON, one
     * compact object per line in ledger order (GW_AUDIT_0003). The ledger is read in fixed chunks, so
     * memory is bounded by the chunk rather than by the requested page size.
     */
    @Requirements({"GW_AUDIT_0003"})
    public void streamNdjson(long after, long endCursor, OutputStream out) throws IOException {
        Instant cutoff = cutoff();
        long position = after;
        while (position < endCursor) {
            List<FetchLogRepository.AuditEntry> chunk = fetchLogRepository.entriesAfter(position, cutoff, CHUNK_SIZE);
            if (chunk.isEmpty()) {
                return;
            }
            StringBuilder lines = new StringBuilder();
            for (FetchLogRepository.AuditEntry entry : chunk) {
                if (entry.id() > endCursor) {
                    break;
                }
                lines.append(serialize(entry)).append('\n');
                position = entry.id();
            }
            out.write(lines.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
            if (chunk.getLast().id() >= endCursor) {
                return;
            }
        }
    }

    /** One export pass over every enabled sink; returns the number of batches enqueued. */
    public int exportPass() {
        int enqueued = 0;
        for (AuditSink sink : sinkRepository.listEnabled()) {
            if (exportBatch(sink).isPresent()) {
                enqueued++;
            }
        }
        return enqueued;
    }

    /**
     * Hands one sink the next batch after its cursor. The delivery row is durable before the cursor
     * moves: a crash in between costs a duplicate, never a gap (GW_AUDIT_0004).
     */
    @Requirements({"GW_AUDIT_0004"})
    public Optional<WebhookDelivery> exportBatch(AuditSink sink) {
        // A batch that is not getting through holds the ledger trim, so it is tried again rather than
        // left for someone to find, and nothing more is queued behind it: the entries wait in the
        // ledger instead of piling up as copies.
        if (deliveryRepository.retryFailedAuditBatches(
                        sink.subscriberId(), Instant.now().minus(FAILED_RETRY))
                > 0) {
            log.warn("audit sink {} has a failed batch; trying it again", sink.name());
        }
        if (deliveryRepository.hasUndeliveredAttemptedAuditBatch(sink.subscriberId())) {
            return Optional.empty();
        }
        long settled = fetchLogRepository.settledMaxId().orElse(sink.cursorPosition());
        List<FetchLogRepository.AuditEntry> entries =
                fetchLogRepository.entriesAfter(sink.cursorPosition(), cutoff(), sink.batchSize()).stream()
                        .filter(entry -> entry.id() <= settled)
                        .toList();
        if (entries.isEmpty()) {
            return Optional.empty();
        }
        long to = entries.getLast().id();
        AuditBatch batch = new AuditBatch(
                WebhookEvent.AUDIT_EXPORT,
                sink.name(),
                Instant.now().toString(),
                sink.cursorPosition(),
                to,
                entries.size(),
                entries);
        WebhookDelivery delivery = deliveryRepository.enqueueAuditBatch(
                sink.subscriberId(), WebhookEvent.AUDIT_EXPORT, serialize(batch), sink.cursorPosition());
        // Enqueue first, advance second: a crash in between costs a duplicate, never a gap. The
        // advance is conditional so it cannot overwrite a cursor this pass did not read — an
        // operator's replay rewind is the case that matters, and a lost advance there means the
        // replay stands and this batch is re-sent, which is the direction GW_AUDIT_0004 chooses.
        if (sinkRepository.advanceCursor(sink.id(), to, sink.cursorPosition()).isEmpty()) {
            log.warn(
                    "audit sink {} cursor moved under an export pass (expected {}); leaving it where it is,"
                            + " batch {}-{} is enqueued and will be re-sent",
                    sink.name(),
                    sink.cursorPosition(),
                    sink.cursorPosition(),
                    to);
        }
        return Optional.of(delivery);
    }

    /** Entries younger than the settling lag are not exported yet; see GW_AUDIT_0004's rationale. */
    private Instant cutoff() {
        return Instant.now().minus(properties.lag());
    }

    private String serialize(FetchLogRepository.AuditEntry entry) {
        try {
            return MAPPER.writeValueAsString(entry);
        } catch (JacksonException e) {
            throw new IllegalStateException("audit entry serialization failed", e);
        }
    }

    private String serialize(AuditBatch batch) {
        try {
            return MAPPER.writeValueAsString(batch);
        } catch (JacksonException e) {
            log.error("audit export batch serialization failed for sink {}", batch.sink(), e);
            throw new IllegalStateException("audit export batch serialization failed", e);
        }
    }
}
