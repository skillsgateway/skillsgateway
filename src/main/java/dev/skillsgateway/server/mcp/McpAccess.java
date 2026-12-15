package dev.skillsgateway.server.mcp;

import dev.skillsgateway.server.auth.IdpBearerAuthentication;
import dev.skillsgateway.server.persistence.AccessToken;
import dev.skillsgateway.server.persistence.Marketplace;
import dev.skillsgateway.server.persistence.MarketplaceRepository;
import io.github.reqstool.annotations.Requirements;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;

/**
 * The one place that decides which marketplaces a request may see (GW_FACADE_0038, GW_AUTH_0092). Every
 * feature answers from this set alone, so a marketplace outside it, whatever the reason, is answered
 * exactly as one that does not exist.
 */
@Requirements({"GW_FACADE_0038", "GW_AUTH_0092"})
class McpAccess {

    private static final Logger log = LoggerFactory.getLogger(McpAccess.class);

    private final MarketplaceRepository marketplaces;
    private final McpSettingsService settings;
    private final McpSkillIndexes indexes;

    McpAccess(MarketplaceRepository marketplaces, McpSettingsService settings, McpSkillIndexes indexes) {
        this.marketplaces = marketplaces;
        this.settings = settings;
        this.indexes = indexes;
    }

    /**
     * Every marketplace the request may see: on a marketplace route that marketplace, on the global route
     * all of them, each only if it is live, its route's setting is on, the credential's scope allows it
     * and a snapshot is served. Ordered by name. On the global route a marketplace whose served snapshot
     * cannot be read is left out and logged, so one broken repository does not fail every listing; its
     * own route still fails closed.
     */
    @Requirements({"GW_FACADE_0038", "GW_AUTH_0092"})
    List<McpSkillIndexes.Served> visible(McpRequest request) {
        if (!request.route().global()) {
            return one(request, request.route().marketplace()).map(List::of).orElse(List.of());
        }
        List<Marketplace> permitted = marketplaces.list().stream()
                .filter(marketplace -> permits(request.authentication(), marketplace.name()))
                .toList();
        Map<String, McpSettingsService.Resolved> resolved = settings.resolveAll(permitted);
        List<McpSkillIndexes.Served> visible = new ArrayList<>();
        for (Marketplace marketplace : permitted) {
            if (resolved.get(marketplace.name()).global().enabled()) {
                try {
                    indexes.served(marketplace.name()).ifPresent(visible::add);
                } catch (RuntimeException e) {
                    log.warn(
                            "MCP global listing left out marketplace {}: its served snapshot could not be read",
                            marketplace.name(),
                            e);
                }
            }
        }
        return visible;
    }

    /** One marketplace, if the request may see it on its route. */
    @Requirements({"GW_FACADE_0038", "GW_AUTH_0092"})
    Optional<McpSkillIndexes.Served> one(McpRequest request, String name) {
        // Scope first, before anything is looked up: what a token may not read it may not probe.
        if (!permits(request.authentication(), name)) {
            return Optional.empty();
        }
        Optional<Marketplace> marketplace = marketplaces.findByName(name);
        if (marketplace.isEmpty()) {
            return Optional.empty();
        }
        McpSettingsService.Resolved resolved =
                settings.resolve(marketplace.get().id());
        boolean on = request.route().global()
                ? resolved.global().enabled()
                : resolved.endpoint().enabled();
        return on ? indexes.served(marketplace.get().name()) : Optional.empty();
    }

    /**
     * Whether the credential may read the marketplace: a gateway token by its scopes, as the facade
     * decides (GW_AUTH_0006); an identity-provider token always, as it carries no scopes. Any other
     * authentication reads nothing.
     */
    @Requirements({"GW_AUTH_0092"})
    static boolean permits(Authentication authentication, String marketplace) {
        if (authentication == null) {
            return false;
        }
        if (authentication.getDetails() instanceof AccessToken token) {
            return token.permitsMarketplace(marketplace);
        }
        return authentication instanceof IdpBearerAuthentication;
    }
}
