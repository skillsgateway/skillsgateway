package dev.skillsgateway.server.admin;

import dev.skillsgateway.server.persistence.Marketplace;
import dev.skillsgateway.server.persistence.MarketplaceRepository;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * Which scope a settings change names (one marketplace, or the global defaults), resolved once so
 * the store and the ledger cannot disagree, plus the detail-string pieces every settings ledger
 * entry shares. Auditors parse these strings, so there is one copy.
 */
public record LedgerScope(Long marketplaceId, String name) {

    /** The ledger's marketplace column is NOT NULL; the global defaults use this placeholder. */
    private static final String GLOBAL_SCOPE = "-";

    /** A blank name is the global scope; an unknown marketplace is a 404. */
    public static LedgerScope of(MarketplaceRepository marketplaces, String marketplaceName) {
        if (marketplaceName == null || marketplaceName.isBlank()) {
            return new LedgerScope(null, null);
        }
        Marketplace marketplace = require(marketplaces, marketplaceName);
        return new LedgerScope(marketplace.id(), marketplace.name());
    }

    /** The named marketplace, or the 404 every settings endpoint answers for one that is not registered. */
    public static Marketplace require(MarketplaceRepository marketplaces, String marketplaceName) {
        return marketplaces
                .findByName(marketplaceName)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "marketplace '%s' not found".formatted(marketplaceName)));
    }

    public String ledgerMarketplace() {
        return marketplaceId == null ? GLOBAL_SCOPE : name;
    }

    public String description() {
        return marketplaceId == null ? "global" : "marketplace(" + name + ")";
    }

    public static String reasonSuffix(String reason) {
        return reason == null || reason.isBlank() ? "" : " reason=" + reason;
    }

    /** The thread that ties one marketplace's entry to the estate-wide act it was part of. */
    public static String bulkSuffix(String correlationId) {
        return correlationId == null || correlationId.isBlank() ? "" : " bulk=" + correlationId;
    }
}
