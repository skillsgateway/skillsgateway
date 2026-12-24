package dev.skillsgateway.server.auth;

import dev.skillsgateway.server.config.SkillsGatewayProperties;
import dev.skillsgateway.server.config.SkillsGatewayProperties.IdpBearer;
import dev.skillsgateway.server.config.SkillsGatewayProperties.MarketplaceMapping;
import dev.skillsgateway.server.persistence.AccessToken;
import dev.skillsgateway.server.persistence.MarketplaceName;
import dev.skillsgateway.server.roles.ClaimValues;
import dev.skillsgateway.server.roles.RolePrincipals;
import io.github.reqstool.annotations.Requirements;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

/**
 * The one rule deciding which marketplaces a credential may read, asked by every read surface: the git
 * facade, the revocation check and both MCP endpoints (GW_AUTH_0094). Each caller asks before it looks
 * anything up and answers a refusal exactly as a marketplace that does not exist, so what a credential
 * may not read it may not probe either (GW_AUTH_0006, GW_AUTH_0092).
 *
 * <ul>
 *   <li>An access token is decided by its scopes, as {@link AccessToken#permitsMarketplace} always has.
 *   <li>An identity-provider bearer token reads every marketplace while
 *       {@code skills-gateway.facade.idp-bearer.marketplaces} is empty, and otherwise exactly those its
 *       claim's values map to, matched as role mapping matches them (GW_AUTH_0061). A missing,
 *       truncated or differently shaped claim carries no value and so reads nothing.
 *   <li>Anything else reads nothing. The read surfaces authenticate only the two kinds above, so this
 *       branch has no caller; it is a refusal so that a new authentication kind starts with no reach
 *       rather than all of it.
 * </ul>
 *
 * <p>The table is validated at construction whether or not identity-provider tokens are enabled, so a
 * malformed entry refuses startup rather than waiting for the day the capability is switched on.
 */
@Component
public class MarketplaceReach {

    private static final Logger log = LoggerFactory.getLogger(MarketplaceReach.class);

    private static final String WHERE = "skills-gateway.facade.idp-bearer.marketplaces[%d]";

    private final String claim;

    /** Claim value to the marketplaces it may read; empty means the table is not in force. */
    private final Map<String, Set<String>> table;

    private final boolean inForce;

    @Autowired
    public MarketplaceReach(SkillsGatewayProperties properties) {
        this(properties.facade().idpBearer(), properties.roles().claim());
        IdpBearer idpBearer = properties.facade().idpBearer();
        if (!idpBearer.enabled()) {
            if (!table.isEmpty()) {
                log.warn(
                        "skills-gateway.facade.idp-bearer.marketplaces has {} entries but identity-provider bearer"
                                + " tokens are disabled; the table does nothing",
                        idpBearer.marketplaces().size());
            }
        } else if (table.isEmpty()) {
            log.info("Identity-provider bearer tokens read every marketplace; set"
                    + " skills-gateway.facade.idp-bearer.marketplaces to scope them");
        } else {
            log.info(
                    "Identity-provider bearer tokens are scoped by claim '{}' to marketplaces {}",
                    claim,
                    table.values().stream()
                            .flatMap(Set::stream)
                            .distinct()
                            .sorted()
                            .toList());
        }
    }

    /** The rule on its own, for a caller that has no properties tree. */
    public MarketplaceReach(IdpBearer idpBearer, String claim) {
        this.inForce = idpBearer.enabled();
        this.claim = claim;
        this.table = validated(idpBearer.marketplaces());
    }

    /** Whether this authentication may read this marketplace, or the virtual catalog by its name. */
    /**
     * What the table allows the holder of these claims, or empty when no table is in force. A token
     * such a person mints must not reach further than their own sign-in would.
     */
    @Requirements({"GW_AUTH_0098"})
    public Optional<Set<String>> reachOf(Map<String, Object> claims) {
        if (!inForce || table.isEmpty()) {
            return Optional.empty();
        }
        Set<String> reach = new TreeSet<>();
        for (String value : ClaimValues.of(claims, claim)) {
            reach.addAll(table.getOrDefault(value, Set.of()));
        }
        return Optional.of(reach);
    }

    @Requirements({"GW_AUTH_0006", "GW_AUTH_0094"})
    public boolean permits(Authentication authentication, String marketplace) {
        if (authentication == null) {
            return false;
        }
        if (authentication.getDetails() instanceof AccessToken token) {
            return token.permitsMarketplace(marketplace);
        }
        if (authentication instanceof IdpBearerAuthentication idp) {
            if (table.isEmpty()) {
                return true;
            }
            for (String value : ClaimValues.of(idp.token().getClaims(), claim)) {
                Set<String> reach = table.get(value);
                if (reach != null && reach.contains(marketplace)) {
                    return true;
                }
            }
            return false;
        }
        return false;
    }

    @Requirements({"GW_AUTH_0094"})
    private static Map<String, Set<String>> validated(List<MarketplaceMapping> declared) {
        Map<String, Set<String>> checked = new LinkedHashMap<>();
        List<MarketplaceMapping> entries = new ArrayList<>(declared);
        for (int i = 0; i < entries.size(); i++) {
            MarketplaceMapping entry = entries.get(i);
            String where = WHERE.formatted(i);
            if (entry == null
                    || entry.claimValue() == null
                    || entry.claimValue().isBlank()) {
                throw new IllegalStateException("%s needs a claim-value".formatted(where));
            }
            // Refused rather than trimmed, so the value matched is the value written (GW_AUTH_0061).
            Optional<String> malformed = RolePrincipals.problem(entry.claimValue());
            if (malformed.isPresent()) {
                throw new IllegalStateException("%s claim-value %s".formatted(where, malformed.get()));
            }
            String marketplace = entry.marketplace();
            // The catalog's name is a marketplace name too, and every name the facade or MCP is asked about
            // has passed MarketplaceName before reach is consulted, so no other form could ever match.
            if (!MarketplaceName.isValid(marketplace)) {
                throw new IllegalStateException("%s marketplace '%s' is not a marketplace name: %s"
                        .formatted(where, marketplace, MarketplaceName.RULE));
            }
            checked.computeIfAbsent(entry.claimValue(), k -> new LinkedHashSet<>())
                    .add(marketplace);
        }
        Map<String, Set<String>> frozen = new LinkedHashMap<>();
        checked.forEach((value, reach) -> frozen.put(value, Set.copyOf(reach)));
        return Map.copyOf(frozen);
    }
}
