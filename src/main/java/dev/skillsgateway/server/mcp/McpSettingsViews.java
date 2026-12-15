package dev.skillsgateway.server.mcp;

import dev.skillsgateway.server.config.SkillsGatewayProperties;
import dev.skillsgateway.server.persistence.Marketplace;
import dev.skillsgateway.server.persistence.MarketplaceRepository;
import io.github.reqstool.annotations.Requirements;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/** The MCP settings as the REST API shows them (GW_FACADE_0039, GW_FACADE_0041). */
@Component
public class McpSettingsViews {

    private static final Logger log = LoggerFactory.getLogger(McpSettingsViews.class);

    private final McpSettingsService settingsService;
    private final MarketplaceRepository marketplaceRepository;
    private final SkillsGatewayProperties properties;
    private final McpSkillIndexes indexes;

    public McpSettingsViews(
            McpSettingsService settingsService,
            MarketplaceRepository marketplaceRepository,
            SkillsGatewayProperties properties,
            McpSkillIndexes indexes) {
        this.settingsService = settingsService;
        this.marketplaceRepository = marketplaceRepository;
        this.properties = properties;
        this.indexes = indexes;
    }

    @Schema(description = "One marketplace's MCP settings")
    public record MarketplaceMcpView(
            @Schema(description = "The marketplace") String name,

            @Schema(description = "Whether the gateway serves MCP at all")
            boolean enabled,

            @Schema(
                    description = "The marketplace's own MCP endpoint, or null while the gateway does not serve MCP"
                            + " or the marketplace's endpoint setting is off",
                    nullable = true)
            String endpointUrl,

            @Schema(description = "Whether the marketplace is served on its own endpoint")
            McpSettingsService.Resolution endpoint,

            @Schema(description = "Whether the marketplace is listed on the global endpoint")
            McpSettingsService.Resolution global,

            @Schema(
                    description = "Skills of the marketplace withheld from MCP, or null when its served snapshot"
                            + " could not be read",
                    nullable = true)
            List<McpWithheldSkill> withheld) {}

    @Schema(description = "One marketplace's row in the estate-wide MCP settings")
    public record MarketplaceRow(
            @Schema(description = "The marketplace") String name,
            McpSettingsService.Resolution endpoint,
            McpSettingsService.Resolution global,

            @Schema(
                    description = "Skills of the marketplace withheld from MCP, or null when its served snapshot"
                            + " could not be read",
                    nullable = true)
            List<McpWithheldSkill> withheld) {}

    @Schema(description = "The global defaults")
    public record Defaults(McpSettingsService.Resolution endpoint, McpSettingsService.Resolution global) {}

    @Schema(description = "The MCP settings across the estate")
    public record McpSettingsView(
            @Schema(description = "Whether the gateway serves MCP at all")
            boolean enabled,

            @Schema(
                    description = "The global MCP endpoint, or null while the gateway does not serve MCP",
                    nullable = true)
            String globalEndpoint,

            @Schema(description = "What a marketplace with no override resolves to")
            Defaults defaults,

            @Schema(description = "Every marketplace and its two settings")
            List<MarketplaceRow> marketplaces) {}

    McpSettingsView estate() {
        List<Marketplace> marketplaces = marketplaceRepository.list();
        Map<String, McpSettingsService.Resolved> all = settingsService.resolveAll(marketplaces);
        McpSettingsService.Resolved defaults = settingsService.resolveDefaults();
        boolean enabled = properties.mcp().enabled();
        return new McpSettingsView(
                enabled,
                enabled ? baseUrl() + McpRoute.PATH : null,
                new Defaults(defaults.endpoint(), defaults.global()),
                marketplaces.stream()
                        .map(marketplace -> new MarketplaceRow(
                                marketplace.name(),
                                all.get(marketplace.name()).endpoint(),
                                all.get(marketplace.name()).global(),
                                withheld(marketplace.name())))
                        .toList());
    }

    /** One marketplace's view; its endpoint address only while that endpoint actually serves it. */
    MarketplaceMcpView marketplace(Marketplace marketplace) {
        McpSettingsService.Resolved resolved = settingsService.resolve(marketplace.id());
        boolean enabled = properties.mcp().enabled();
        return new MarketplaceMcpView(
                marketplace.name(),
                enabled,
                enabled && resolved.endpoint().enabled() ? baseUrl() + McpRoute.PATH + "/" + marketplace.name() : null,
                resolved.endpoint(),
                resolved.global(),
                withheld(marketplace.name()));
    }

    /**
     * The skills of the served snapshot that MCP withholds, and why (GW_FACADE_0041), from the index the
     * serving surface shares, so it is built at most once per served commit. {@code null} when the
     * snapshot cannot be read: one marketplace's broken storage must not fail the whole page.
     */
    @Requirements({"GW_FACADE_0041"})
    private List<McpWithheldSkill> withheld(String marketplace) {
        try {
            return indexes.withheld(marketplace);
        } catch (RuntimeException e) {
            log.warn(
                    "MCP withheld skills of marketplace {} are unknown: its served snapshot could not be read",
                    marketplace,
                    e);
            return null;
        }
    }

    /** The current request's base URL, which honours the forwarded headers Spring is configured to trust. */
    private static String baseUrl() {
        return ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString();
    }
}
