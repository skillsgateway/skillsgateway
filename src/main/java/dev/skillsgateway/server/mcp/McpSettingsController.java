package dev.skillsgateway.server.mcp;

import dev.skillsgateway.server.config.SkillsGatewayProperties;
import dev.skillsgateway.server.persistence.Marketplace;
import dev.skillsgateway.server.persistence.MarketplaceRepository;
import dev.skillsgateway.server.roles.RoleService;
import io.github.reqstool.annotations.Requirements;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * The MCP settings (GW_FACADE_0039). Changing them is administrator-only; reading one marketplace's
 * is open to any session, as its Settings page is. The REST surface stays available while MCP is
 * off, so settings can be prepared before it is enabled.
 */
@RestController
@RequestMapping("/api/v1")
@Requirements({"GW_FACADE_0039"})
public class McpSettingsController {

    private final McpSettingsService settingsService;
    private final MarketplaceRepository marketplaceRepository;
    private final RoleService roleService;
    private final SkillsGatewayProperties properties;
    private final McpSkillIndexes indexes;

    public McpSettingsController(
            McpSettingsService settingsService,
            MarketplaceRepository marketplaceRepository,
            RoleService roleService,
            SkillsGatewayProperties properties,
            McpSkillIndexes indexes) {
        this.settingsService = settingsService;
        this.marketplaceRepository = marketplaceRepository;
        this.roleService = roleService;
        this.properties = properties;
        this.indexes = indexes;
    }

    @Schema(description = "Change MCP settings; an omitted setting is left as it is")
    public record McpSettingsRequest(
            @Schema(description = "Whether the scope is served on its own MCP endpoint")
            Boolean endpoint,

            @Schema(description = "Whether the scope is listed on the global MCP endpoint")
            Boolean global,

            @Schema(description = "Optional note recorded with the change and on the audit ledger")
            String reason) {}

    @Schema(description = "One marketplace's MCP settings")
    public record MarketplaceMcpView(
            @Schema(description = "The marketplace") String name,

            @Schema(description = "Whether the gateway serves MCP at all")
            boolean enabled,

            @Schema(
                    description = "The marketplace's own MCP endpoint, or null while the gateway does not serve MCP",
                    nullable = true)
            String endpointUrl,

            @Schema(description = "Whether the marketplace is served on its own endpoint")
            McpSettingsService.Resolution endpoint,

            @Schema(description = "Whether the marketplace is listed on the global endpoint")
            McpSettingsService.Resolution global,

            @Schema(description = "Skills of the marketplace withheld from MCP")
            List<McpWithheldSkill> withheld) {}

    @Schema(description = "One marketplace's row in the estate-wide MCP settings")
    public record MarketplaceRow(
            @Schema(description = "The marketplace") String name,
            McpSettingsService.Resolution endpoint,
            McpSettingsService.Resolution global,

            @Schema(description = "Skills of the marketplace withheld from MCP")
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

    @GetMapping("/mcp/settings")
    @Requirements({"GW_FACADE_0039"})
    @Tag(name = "MCP")
    @Operation(
            summary = "The MCP settings across the estate",
            description = "Whether MCP is enabled, the global endpoint, the global defaults and each"
                    + " marketplace's two settings, each with the source that decided it. Administrator-only.")
    @ApiResponse(responseCode = "200", description = "The MCP settings")
    @ApiResponse(responseCode = "403", description = "Caller does not hold the administrative role")
    public McpSettingsView settings(Authentication authentication) {
        roleService.requireAdmin(authentication);
        return view();
    }

    @PutMapping("/mcp/settings")
    @Requirements({"GW_FACADE_0039"})
    @Tag(name = "MCP")
    @Operation(
            summary = "Set the global MCP defaults",
            description = "Sets the global default of the endpoint and global settings; a marketplace with no"
                    + " override resolves from them. An omitted setting is left as it is. Each change is on the"
                    + " audit ledger. Administrator-only.")
    @ApiResponse(responseCode = "200", description = "The MCP settings after the change")
    @ApiResponse(responseCode = "403", description = "Caller does not hold the administrative role")
    @ApiResponse(responseCode = "422", description = "Neither setting was given")
    public McpSettingsView setDefaults(@RequestBody McpSettingsRequest request, Authentication authentication) {
        roleService.requireAdmin(authentication);
        apply(request, null, authentication.getName());
        return view();
    }

    @GetMapping("/marketplaces/{name}/mcp")
    @Requirements({"GW_FACADE_0039"})
    @Tag(name = "Marketplaces")
    @Operation(
            summary = "A marketplace's MCP settings",
            description = "Whether MCP is enabled, the marketplace's endpoint address (null while MCP is off),"
                    + " its two settings with the source that decided each, and its withheld skills. Open to any"
                    + " session, as the marketplace's Settings page is.")
    @ApiResponse(responseCode = "200", description = "The marketplace's MCP settings")
    @ApiResponse(responseCode = "404", description = "Named marketplace not found")
    public MarketplaceMcpView marketplace(@PathVariable String name) {
        return marketplaceView(requireMarketplace(name));
    }

    @PutMapping("/marketplaces/{name}/mcp")
    @Requirements({"GW_FACADE_0039"})
    @Tag(name = "Marketplaces")
    @Operation(
            summary = "Set a marketplace's MCP settings",
            description = "Sets the marketplace's own override of the endpoint and global settings. An omitted"
                    + " setting is left as it is. An override stays in force when it equals the global default."
                    + " Each change is on the audit ledger. Administrator-only.")
    @ApiResponse(responseCode = "200", description = "The marketplace's MCP settings after the change")
    @ApiResponse(responseCode = "403", description = "Caller does not hold the administrative role")
    @ApiResponse(responseCode = "404", description = "Named marketplace not found")
    @ApiResponse(responseCode = "422", description = "Neither setting was given")
    public MarketplaceMcpView setMarketplace(
            @PathVariable String name, @RequestBody McpSettingsRequest request, Authentication authentication) {
        roleService.requireAdmin(authentication);
        Marketplace marketplace = requireMarketplace(name);
        apply(request, marketplace.name(), authentication.getName());
        return marketplaceView(marketplace);
    }

    private void apply(McpSettingsRequest request, String marketplace, String principal) {
        if (request == null || (request.endpoint() == null && request.global() == null)) {
            throw new ResponseStatusException(
                    HttpStatus.UNPROCESSABLE_CONTENT, "give at least one of 'endpoint' and 'global'");
        }
        if (request.endpoint() != null) {
            settingsService.set(
                    McpSetting.ENDPOINT, request.endpoint(), marketplace, request.reason(), principal, null);
        }
        if (request.global() != null) {
            settingsService.set(McpSetting.GLOBAL, request.global(), marketplace, request.reason(), principal, null);
        }
    }

    private Marketplace requireMarketplace(String name) {
        return marketplaceRepository
                .findByName(name)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "marketplace '%s' not found".formatted(name)));
    }

    private McpSettingsView view() {
        List<Marketplace> marketplaces = marketplaceRepository.list();
        Map<String, McpSettingsService.Resolved> all = settingsService.resolveAll(marketplaces);
        McpSettingsService.Resolved defaults = settingsService.resolveDefaults();
        boolean enabled = properties.mcp().enabled();
        return new McpSettingsView(
                enabled,
                enabled ? baseUrl() + "/mcp" : null,
                new Defaults(defaults.endpoint(), defaults.global()),
                marketplaces.stream()
                        .map(marketplace -> new MarketplaceRow(
                                marketplace.name(),
                                all.get(marketplace.name()).endpoint(),
                                all.get(marketplace.name()).global(),
                                withheld(marketplace.name())))
                        .toList());
    }

    private MarketplaceMcpView marketplaceView(Marketplace marketplace) {
        McpSettingsService.Resolved resolved = settingsService.resolve(marketplace.id());
        boolean enabled = properties.mcp().enabled();
        return new MarketplaceMcpView(
                marketplace.name(),
                enabled,
                enabled ? baseUrl() + "/mcp/" + marketplace.name() : null,
                resolved.endpoint(),
                resolved.global(),
                withheld(marketplace.name()));
    }

    /** The skills of the served snapshot that MCP withholds, and why (GW_FACADE_0041). */
    @Requirements({"GW_FACADE_0041"})
    private List<McpWithheldSkill> withheld(String marketplace) {
        return indexes.withheld(marketplace);
    }

    /** The current request's base URL, which honours the forwarded headers Spring is configured to trust. */
    private static String baseUrl() {
        return ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString();
    }
}
