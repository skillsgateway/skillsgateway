package dev.skillsgateway.server.mcp;

import dev.skillsgateway.server.persistence.MarketplaceName;
import java.util.Optional;

/**
 * Which MCP endpoint a request reached (GW_FACADE_0038): the global one, or one marketplace's.
 *
 * @param marketplace the marketplace of a marketplace route, {@code null} on the global route
 */
public record McpRoute(String marketplace) {

    public static final String PATH = "/mcp";

    public static final McpRoute GLOBAL = new McpRoute(null);

    public boolean global() {
        return marketplace == null;
    }

    /** The route's path, also the {@code ref} of its ledger entries. */
    public String path() {
        return global() ? PATH : PATH + "/" + marketplace;
    }

    /** The metric's closed vocabulary for this route (GW_OBSERVABILITY_0009). */
    public String kind() {
        return global() ? "global" : "marketplace";
    }

    /**
     * The route a servlet path-info names: none for the global endpoint, {@code /<name>} for a
     * marketplace. Anything else, a deeper path or a name no marketplace could have, is no route.
     */
    public static Optional<McpRoute> of(String pathInfo) {
        if (pathInfo == null) {
            return Optional.of(GLOBAL);
        }
        if (!pathInfo.startsWith("/")) {
            return Optional.empty();
        }
        String name = pathInfo.substring(1);
        return MarketplaceName.isValid(name) ? Optional.of(new McpRoute(name)) : Optional.empty();
    }
}
