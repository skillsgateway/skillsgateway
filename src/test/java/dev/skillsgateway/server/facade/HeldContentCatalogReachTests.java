package dev.skillsgateway.server.facade;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.skillsgateway.server.auth.MarketplaceReach;
import dev.skillsgateway.server.catalog.CatalogService;
import dev.skillsgateway.server.catalog.CatalogService.CatalogInfo;
import dev.skillsgateway.server.catalog.CatalogService.Constituent;
import dev.skillsgateway.server.facade.HeldContentController.HeldContentQuery;
import dev.skillsgateway.server.facade.HeldContentController.HeldContentRequest;
import dev.skillsgateway.server.observability.GatewayMetrics;
import dev.skillsgateway.server.persistence.SnapshotRepository;
import dev.skillsgateway.server.persistence.SnapshotRepository.MarketplaceSha;
import io.github.reqstool.annotations.SVCs;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.core.Authentication;

/**
 * Which pairs a catalog credential's question reaches the snapshot query with (GW_FACADE_0043), in
 * the states an integration context cannot hold at once: the catalog disabled, not yet built,
 * unreadable, and a credential without catalog reach. Every one of them must ask about nothing the
 * credential's own reach does not already permit.
 */
class HeldContentCatalogReachTests {

    private static final String SHA = "a".repeat(40);
    private static final String CONSTITUENT = "constituent";

    private final SnapshotRepository snapshots = mock(SnapshotRepository.class);
    private final FetchAuditHook auditHook = mock(FetchAuditHook.class);
    private final MarketplaceReach reach = mock(MarketplaceReach.class);
    private final CatalogService catalog = mock(CatalogService.class);
    private final Authentication authentication = mock(Authentication.class);

    private final HeldContentController controller = new HeldContentController(
            snapshots,
            auditHook,
            new GatewayMetrics(ObservationRegistry.NOOP, new SimpleMeterRegistry()),
            reach,
            catalog);

    private static final CatalogInfo SERVED = new CatalogInfo(
            "catalog", "b".repeat(40), Instant.EPOCH, List.of(new Constituent(CONSTITUENT, SHA)), List.of());

    /** Reach only to the catalog, unless a test says otherwise. */
    private void catalogOnly(boolean enabled) {
        when(auditHook.currentAuthentication()).thenReturn(authentication);
        when(catalog.enabled()).thenReturn(enabled);
        when(catalog.name()).thenReturn("catalog");
        when(reach.permits(authentication, "catalog")).thenReturn(true);
        when(reach.permits(authentication, CONSTITUENT)).thenReturn(false);
        when(snapshots.heldContent(any())).thenReturn(List.of());
    }

    @SuppressWarnings("unchecked")
    private List<MarketplaceSha> asked() {
        controller.status(new HeldContentRequest(List.of(new HeldContentQuery(CONSTITUENT, SHA))));
        ArgumentCaptor<List<MarketplaceSha>> captor = ArgumentCaptor.forClass(List.class);
        verify(snapshots).heldContent(captor.capture());
        return captor.getValue();
    }

    @Test
    @SVCs({"SVC_GW_FACADE_0050"})
    void a_constituent_of_the_served_catalog_is_asked_about() throws Exception {
        catalogOnly(true);
        when(catalog.served()).thenReturn(Optional.of(SERVED));

        assertThat(asked()).containsExactly(new MarketplaceSha(CONSTITUENT, SHA));
    }

    @Test
    @SVCs({"SVC_GW_FACADE_0051"})
    void a_disabled_catalog_widens_nothing_and_is_not_even_read() throws Exception {
        catalogOnly(false);
        when(catalog.served()).thenReturn(Optional.of(SERVED));

        assertThat(asked()).isEmpty();
        verify(catalog, never()).served();
    }

    @Test
    @SVCs({"SVC_GW_FACADE_0051"})
    void a_catalog_not_yet_built_widens_nothing() throws Exception {
        catalogOnly(true);
        when(catalog.served()).thenReturn(Optional.empty());

        assertThat(asked()).isEmpty();
    }

    @Test
    @SVCs({"SVC_GW_FACADE_0051"})
    void an_unreadable_catalog_fails_closed_rather_than_failing_the_request() throws Exception {
        catalogOnly(true);
        when(catalog.served()).thenThrow(new IOException("ref lock"));

        assertThat(asked()).isEmpty();
    }

    @Test
    @SVCs({"SVC_GW_FACADE_0051"})
    void a_credential_without_catalog_reach_is_not_widened() throws Exception {
        catalogOnly(true);
        when(reach.permits(eq(authentication), eq("catalog"))).thenReturn(false);
        when(catalog.served()).thenReturn(Optional.of(SERVED));

        assertThat(asked()).isEmpty();
        verify(catalog, never()).served();
    }

    @Test
    @SVCs({"SVC_GW_FACADE_0051"})
    void a_marketplace_outside_the_served_revision_is_not_asked_about() throws Exception {
        catalogOnly(true);
        when(catalog.served())
                .thenReturn(Optional.of(new CatalogInfo(
                        "catalog", "b".repeat(40), Instant.EPOCH, List.of(new Constituent("other", SHA)), List.of())));

        assertThat(asked()).isEmpty();
    }
}
