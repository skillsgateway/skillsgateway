package dev.skillsgateway.server.mcp;

import dev.skillsgateway.server.admin.AdminAuditLogger;
import dev.skillsgateway.server.admin.LedgerScope;
import dev.skillsgateway.server.persistence.Marketplace;
import dev.skillsgateway.server.persistence.MarketplaceRepository;
import io.github.reqstool.annotations.Requirements;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * The MCP endpoint and global settings (GW_FACADE_0039), resolved the way the vetting chain's are:
 * the marketplace's own override, else the global default, else the built-in default of off, with the
 * deciding source travelling with the value. Every change goes through here, so the API, the bulk
 * edit and the declarative estate share one validation and one ledger shape, and a change commits
 * with its ledger entry or not at all.
 */
@Service
@Requirements({"GW_FACADE_0039"})
public class McpSettingsService {

    public static final String EVENT_ENDPOINT_ENABLED = "mcp-endpoint-enabled";
    public static final String EVENT_ENDPOINT_DISABLED = "mcp-endpoint-disabled";
    public static final String EVENT_GLOBAL_INCLUDED = "mcp-global-included";
    public static final String EVENT_GLOBAL_EXCLUDED = "mcp-global-excluded";
    public static final String EVENT_CLEARED = "mcp-setting-cleared";
    public static final String EVENT_REASON_UPDATED = "mcp-setting-reason-updated";

    private final McpSettingsRepository repository;
    private final MarketplaceRepository marketplaceRepository;
    private final AdminAuditLogger auditLogger;

    public McpSettingsService(
            McpSettingsRepository repository,
            MarketplaceRepository marketplaceRepository,
            AdminAuditLogger auditLogger) {
        this.repository = repository;
        this.marketplaceRepository = marketplaceRepository;
        this.auditLogger = auditLogger;
    }

    /** One setting's effective value and the setting that decided it. */
    @Schema(description = "An MCP setting's effective value, and where it came from")
    public record Resolution(
            @Schema(description = "Whether the setting is on")
            boolean enabled,

            @Schema(description = "Which setting decided the value")
            McpSettingSource source,

            @Schema(description = "The reason recorded with the deciding setting, or null")
            String reason,

            @Schema(description = "Who made the deciding setting, or null for the default")
            String updatedBy,

            @Schema(description = "When the deciding setting was made, or null for the default")
            Instant updatedAt) {}

    /** Both settings of one marketplace, or of the global defaults. */
    @Schema(description = "A scope's two MCP settings")
    public record Resolved(
            @Schema(description = "Whether the scope is served on its own endpoint")
            Resolution endpoint,

            @Schema(description = "Whether the scope is listed on the global endpoint")
            Resolution global) {

        public Resolution of(McpSetting setting) {
            return setting == McpSetting.ENDPOINT ? endpoint : global;
        }
    }

    /** A marketplace's two settings: override, else global default, else off. */
    @Requirements({"GW_FACADE_0039"})
    public Resolved resolve(long marketplaceId) {
        return resolved(repository.findFor(marketplaceId), marketplaceId);
    }

    /** What a marketplace with no override resolves to: the global default, else off. */
    @Requirements({"GW_FACADE_0039"})
    public Resolved resolveDefaults() {
        return resolved(repository.findGlobal(), null);
    }

    /** Every live marketplace's resolution, from one read of the table. */
    public Map<String, Resolved> resolveAll(List<Marketplace> marketplaces) {
        List<McpSettingRow> rows = repository.listAll();
        Map<String, Resolved> all = new LinkedHashMap<>();
        for (Marketplace marketplace : marketplaces) {
            all.put(marketplace.name(), resolved(rows, marketplace.id()));
        }
        return all;
    }

    /**
     * Sets a setting globally ({@code marketplaceName} null) or for one marketplace. An override that
     * already holds the value and the reason is left alone and unaudited, so a repeat changes
     * nothing. One that holds the value under a different non-blank reason has its reason replaced,
     * recorded as {@link #EVENT_REASON_UPDATED}; a blank reason on a repeat does not erase the stored
     * one. Any other change is written and recorded. Answers whether anything was written.
     */
    @Requirements({"GW_FACADE_0039"})
    @Transactional
    public boolean set(
            McpSetting setting,
            boolean enabled,
            String marketplaceName,
            String reason,
            String principal,
            String correlationId) {
        return write(setting, enabled, marketplaceName, reason, principal, correlationId, true);
    }

    /**
     * Sets a setting's value only: an override that already holds the value is left alone whatever its
     * reason. What a bulk change uses, so its preview's "already as asked, writes nothing" stays true
     * however the note of the act differs from the notes the marketplaces hold.
     */
    @Requirements({"GW_FACADE_0039", "GW_FACADE_0040"})
    @Transactional
    public boolean setValue(
            McpSetting setting,
            boolean enabled,
            String marketplaceName,
            String reason,
            String principal,
            String correlationId) {
        return write(setting, enabled, marketplaceName, reason, principal, correlationId, false);
    }

    private boolean write(
            McpSetting setting,
            boolean enabled,
            String marketplaceName,
            String reason,
            String principal,
            String correlationId,
            boolean reasonAlone) {
        LedgerScope scope = scopeOf(marketplaceName);
        String newReason = blankToNull(reason);
        // Locked: the decision below and the write it leads to see the same row.
        McpSettingRow existing =
                repository.findForUpdate(scope.marketplaceId(), setting).orElse(null);
        if (existing != null && existing.enabled() == enabled) {
            if (!reasonAlone || newReason == null || newReason.equals(existing.reason())) {
                return false;
            }
            repository.upsert(scope.marketplaceId(), setting, enabled, newReason, principal);
            audit(principal, scope, EVENT_REASON_UPDATED, setting, reason, correlationId);
            return true;
        }
        repository.upsert(scope.marketplaceId(), setting, enabled, newReason, principal);
        audit(principal, scope, eventFor(setting, enabled), setting, reason, correlationId);
        return true;
    }

    /**
     * Removes a marketplace's override so it resolves from the global default again. Answers whether
     * there was one; a scope with none writes nothing and is not audited.
     */
    @Requirements({"GW_FACADE_0039"})
    @Transactional
    public boolean clear(
            McpSetting setting, String marketplaceName, String reason, String principal, String correlationId) {
        LedgerScope scope = scopeOf(marketplaceName);
        if (scope.marketplaceId() == null) {
            throw new ResponseStatusException(
                    HttpStatus.UNPROCESSABLE_CONTENT, "an override is cleared for a marketplace, not globally");
        }
        if (!repository.delete(scope.marketplaceId(), setting)) {
            return false;
        }
        audit(principal, scope, EVENT_CLEARED, setting, reason, correlationId);
        return true;
    }

    private void audit(
            String principal,
            LedgerScope scope,
            String event,
            McpSetting setting,
            String reason,
            String correlationId) {
        auditLogger.record(
                principal,
                scope.ledgerMarketplace(),
                event,
                null,
                "setting=%s scope=%s%s%s"
                        .formatted(
                                setting.wire(),
                                scope.description(),
                                LedgerScope.reasonSuffix(reason),
                                LedgerScope.bulkSuffix(correlationId)));
    }

    private static String eventFor(McpSetting setting, boolean enabled) {
        return switch (setting) {
            case ENDPOINT -> enabled ? EVENT_ENDPOINT_ENABLED : EVENT_ENDPOINT_DISABLED;
            case GLOBAL -> enabled ? EVENT_GLOBAL_INCLUDED : EVENT_GLOBAL_EXCLUDED;
        };
    }

    private static Resolved resolved(List<McpSettingRow> rows, Long marketplaceId) {
        Map<McpSetting, McpSettingRow> own = new HashMap<>();
        Map<McpSetting, McpSettingRow> global = new HashMap<>();
        for (McpSettingRow row : rows) {
            if (row.marketplaceId() == null) {
                global.put(row.setting(), row);
            } else if (row.marketplaceId().equals(marketplaceId)) {
                own.put(row.setting(), row);
            }
        }
        return new Resolved(
                resolution(own.get(McpSetting.ENDPOINT), global.get(McpSetting.ENDPOINT)),
                resolution(own.get(McpSetting.GLOBAL), global.get(McpSetting.GLOBAL)));
    }

    private static Resolution resolution(McpSettingRow own, McpSettingRow global) {
        if (own != null) {
            return of(own, McpSettingSource.MARKETPLACE);
        }
        if (global != null) {
            return of(global, McpSettingSource.GLOBAL);
        }
        return new Resolution(false, McpSettingSource.DEFAULT, null, null, null);
    }

    private static Resolution of(McpSettingRow row, McpSettingSource source) {
        return new Resolution(row.enabled(), source, row.reason(), row.updatedBy(), row.updatedAt());
    }

    private LedgerScope scopeOf(String marketplaceName) {
        return LedgerScope.of(marketplaceRepository, marketplaceName);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
