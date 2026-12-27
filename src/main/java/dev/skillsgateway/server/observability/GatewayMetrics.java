package dev.skillsgateway.server.observability;

import io.github.reqstool.annotations.Requirements;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * The one place gateway telemetry names live (GW_OBSERVABILITY_0003). Everything here is <em>recorded</em>
 * unconditionally — through the auto-configured registries, which exist whether or not anything
 * exports — so enabling OpenTelemetry export in a deployment ({@code arconia.otel.enabled=true},
 * or the local {@code observability} profile) publishes these without any gateway change. Export
 * stays opt-in; nothing here attempts it.
 *
 * <p>Every tag is a closed vocabulary by construction ({@code outcome}, {@code decision},
 * {@code event}) — never a marketplace, SHA or principal. Those dimensions belong to the adoption
 * API, where cardinality is a query result rather than a time series.
 */
@Component
public class GatewayMetrics {

    /** Timer/span around one ingestion, tagged {@code outcome=success|error}. */
    public static final String INGESTION = "skills_gateway.ingestion";

    /** Timer/span around one approval decision, tagged {@code decision=approve|reject}. */
    public static final String APPROVAL = "skills_gateway.approval";

    /** Counter of facade fetch events, tagged {@code event=info-refs|upload-pack}. */
    public static final String FACADE_FETCHES = "skills_gateway.facade.fetches";

    /** Counter of catalog names withheld because more than one marketplace claimed them. */
    public static final String CATALOG_COLLISIONS = "skills_gateway.catalog.collisions";

    /**
     * Counter of answers the revocation check gave, tagged {@code state=approved|revoked|unknown}.
     * The interesting series is {@code revoked}: it says clients are still holding content that has
     * been withdrawn, which is the one thing nothing else in the gateway can observe.
     */
    public static final String HELD_CONTENT_ANSWERS = "skills_gateway.facade.held_content_answers";

    /** Counter of skill loads served over MCP, tagged {@code route=global|marketplace} and nothing else. */
    public static final String MCP_LOADS = "skills_gateway.mcp.loads";

    /**
     * Rows in the audit ledger (GW_RETENTION_0009). "The table that ends the deployment" is only
     * visible before it does if somebody is watching the number.
     */
    public static final String LEDGER_DEPTH = "skills_gateway.ledger.entries";

    /**
     * Seconds since the oldest ledger entry no enabled export sink has taken, or zero when there is
     * nothing un-exported.
     *
     * <p>This is the gauge for the deployment the trim deliberately does nothing in: with no sink,
     * nothing is eligible and the ledger grows forever, and this is where that shows up as a rising
     * line rather than as a surprise. It is <em>defined</em> and not absent in that case, because a
     * missing series is one nobody alerts on.
     */
    public static final String LEDGER_EXPORT_LAG = "skills_gateway.ledger.export_lag_seconds";

    private final ObservationRegistry observations;
    private final MeterRegistry meters;

    public GatewayMetrics(ObservationRegistry observations, MeterRegistry meters) {
        this.observations = observations;
        this.meters = meters;
    }

    /** Times one ingestion as an observation (a timer always; a span when tracing is on). */
    @Requirements({"GW_OBSERVABILITY_0003"})
    public <T> T observeIngestion(Supplier<T> work) {
        return observe(INGESTION, null, null, work);
    }

    /** Times one approval decision; a refusal (e.g. vetting-blocked) is the observation's error. */
    @Requirements({"GW_OBSERVABILITY_0003"})
    public <T> T observeApproval(String decision, Supplier<T> work) {
        return observe(APPROVAL, "decision", decision, work);
    }

    /**
     * Counts one catalog name withheld for a collision. Untagged: the contested name is
     * unbounded-cardinality, and it is on the ledger, which is where an operator looks for which.
     */
    @Requirements({"GW_FACADE_0029"})
    public void catalogCollision() {
        meters.counter(CATALOG_COLLISIONS).increment();
    }

    /** Counts one facade fetch entry by its event kind; the HTTP span already exists server-side. */
    @Requirements({"GW_OBSERVABILITY_0003"})
    public void facadeFetch(String event) {
        meters.counter(FACADE_FETCHES, "event", event).increment();
    }

    /**
     * Counts one skill load over MCP (GW_OBSERVABILITY_0009) by the kind of route that served it,
     * {@code global} or {@code marketplace}. Which skill, marketplace and reader are on the ledger and in
     * the adoption report, where the figure's caveats travel with it.
     */
    @Requirements({"GW_OBSERVABILITY_0009"})
    public void mcpLoad(String route) {
        meters.counter(MCP_LOADS, "route", route).increment();
    }

    /** Counts one answer the revocation check gave (GW_FACADE_0031), by the state it reported. */
    @Requirements({"GW_OBSERVABILITY_0003", "GW_FACADE_0031"})
    public void heldContentAnswer(String state) {
        meters.counter(HELD_CONTENT_ANSWERS, "state", state).increment();
    }

    /**
     * The one wrapping shape: start, tag the outcome explicitly, record the error, rethrow. The
     * wrapped work's behavior — result or exception — is untouched.
     */
    private <T> T observe(String name, String tagKey, String tagValue, Supplier<T> work) {
        Observation observation = Observation.start(name, observations);
        if (tagKey != null) {
            observation.lowCardinalityKeyValue(tagKey, tagValue);
        }
        try {
            T result = work.get();
            observation.lowCardinalityKeyValue("outcome", "success");
            return result;
        } catch (RuntimeException e) {
            observation.lowCardinalityKeyValue("outcome", "error");
            // An ingest failure's messages can quote a credential, so only its class is traced.
            observation.error(
                    INGESTION.equals(name)
                            ? new IllegalStateException(e.getClass().getName() + " (see the log)")
                            : e);
            throw e;
        } finally {
            observation.stop();
        }
    }
}
