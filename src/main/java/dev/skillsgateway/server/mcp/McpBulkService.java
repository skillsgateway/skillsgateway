package dev.skillsgateway.server.mcp;

import dev.skillsgateway.server.admin.BulkRequests;
import dev.skillsgateway.server.vetting.BulkChainResult;
import io.github.reqstool.annotations.Requirements;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * One MCP settings change applied to several marketplaces as a single audited act (GW_FACADE_0040),
 * by the rules {@code VettingChainBulkService} follows: validate the whole request before any write,
 * then apply per marketplace through {@link McpSettingsService}, so a bulk change cannot drift from a
 * single one in validation or ledger shape. A marketplace's refusal is its own outcome. The result
 * type is the vetting chain's, whose shape (counts, per-marketplace outcomes, correlation id) is
 * not specific to the chain.
 */
@Service
public class McpBulkService {

    private final McpSettingsService settingsService;

    public McpBulkService(McpSettingsService settingsService) {
        this.settingsService = settingsService;
    }

    @Requirements({"GW_FACADE_0040"})
    public BulkChainResult apply(McpBulkChange request, String principal) {
        if (request == null || request.action() == null || request.action().isBlank()) {
            throw BulkRequests.unprocessable("the 'action' field is required (set-endpoint, set-global or clear)");
        }
        McpBulkChange.Action action = BulkRequests.parse(() -> McpBulkChange.Action.of(request.action()));
        List<String> marketplaces = BulkRequests.distinctNames(request.marketplaces());
        List<McpSetting> toClear = List.of();
        if (action == McpBulkChange.Action.CLEAR) {
            toClear = clearKinds(request.settings());
        } else if (request.value() == null) {
            throw BulkRequests.unprocessable("the 'value' field is required (true or false)");
        }

        String correlationId = UUID.randomUUID().toString();
        List<BulkChainResult.Outcome> results = new ArrayList<>(marketplaces.size());
        for (String marketplace : marketplaces) {
            results.add(applyOne(action, toClear, request, marketplace, principal, correlationId));
        }
        return BulkChainResult.of(correlationId, results);
    }

    private BulkChainResult.Outcome applyOne(
            McpBulkChange.Action action,
            List<McpSetting> toClear,
            McpBulkChange request,
            String marketplace,
            String principal,
            String correlationId) {
        try {
            return switch (action) {
                case SET_ENDPOINT -> set(McpSetting.ENDPOINT, request, marketplace, principal, correlationId);
                case SET_GLOBAL -> set(McpSetting.GLOBAL, request, marketplace, principal, correlationId);
                case CLEAR -> clear(toClear, request.reason(), marketplace, principal, correlationId);
            };
        } catch (ResponseStatusException e) {
            return new BulkChainResult.Outcome(marketplace, BulkChainResult.Status.FAILED, e.getReason());
        }
    }

    private BulkChainResult.Outcome set(
            McpSetting setting, McpBulkChange request, String marketplace, String principal, String correlationId) {
        boolean changed = settingsService.setValue(
                setting, request.value(), marketplace, request.reason(), principal, correlationId);
        String detail = "%s=%s".formatted(setting.wire(), request.value());
        return changed
                ? new BulkChainResult.Outcome(marketplace, BulkChainResult.Status.APPLIED, detail)
                : new BulkChainResult.Outcome(marketplace, BulkChainResult.Status.UNCHANGED, "already set: " + detail);
    }

    /** Clearing is idempotent: a marketplace with no such override is unchanged and writes nothing. */
    private BulkChainResult.Outcome clear(
            List<McpSetting> settings, String reason, String marketplace, String principal, String correlationId) {
        List<String> cleared = new ArrayList<>();
        for (McpSetting setting : settings) {
            if (settingsService.clear(setting, marketplace, reason, principal, correlationId)) {
                cleared.add(setting.wire());
            }
        }
        return cleared.isEmpty()
                ? new BulkChainResult.Outcome(
                        marketplace, BulkChainResult.Status.UNCHANGED, "no override of that kind to clear")
                : new BulkChainResult.Outcome(
                        marketplace, BulkChainResult.Status.APPLIED, "cleared " + String.join(", ", cleared));
    }

    private static List<McpSetting> clearKinds(List<String> requested) {
        if (requested == null || requested.isEmpty()) {
            return List.of(McpSetting.values());
        }
        LinkedHashSet<McpSetting> kinds = new LinkedHashSet<>();
        for (String name : requested) {
            kinds.add(BulkRequests.parse(() -> McpSetting.of(name)));
        }
        return List.copyOf(kinds);
    }
}
