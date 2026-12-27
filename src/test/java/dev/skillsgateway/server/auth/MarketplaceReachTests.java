package dev.skillsgateway.server.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.skillsgateway.server.config.SkillsGatewayProperties.IdpBearer;
import dev.skillsgateway.server.config.SkillsGatewayProperties.MarketplaceMapping;
import dev.skillsgateway.server.persistence.AccessToken;
import io.github.reqstool.annotations.SVCs;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * The shared reach rule on its own (SVC_GW_AUTH_0120): every credential kind, the exact match, and
 * the startup refusals. The surfaces that call it are covered end to end by SVC_GW_AUTH_0117–0119.
 */
class MarketplaceReachTests {

    private static final String CATALOG = "catalog";

    private static final List<MarketplaceMapping> TABLE = List.of(
            new MarketplaceMapping("grp-a", "alpha"),
            new MarketplaceMapping("grp-cat", CATALOG),
            new MarketplaceMapping("grp-a", "gamma"));

    private static MarketplaceReach empty() {
        return new MarketplaceReach(new IdpBearer(true, null, List.of()), "groups");
    }

    private static MarketplaceReach mapped() {
        return new MarketplaceReach(new IdpBearer(true, null, TABLE), "groups");
    }

    private static Authentication idp(Map<String, Object> claims) {
        Jwt.Builder jwt = Jwt.withTokenValue("t").header("alg", "RS256").subject("alice");
        claims.forEach(jwt::claim);
        return new IdpBearerAuthentication("alice", jwt.build());
    }

    private static Authentication pat(List<String> scopes, List<String> apiScopes) {
        AccessToken token = new AccessToken(
                1, "alice", "t", "h", Instant.EPOCH, null, scopes, null, null, false, apiScopes, null, null);
        UsernamePasswordAuthenticationToken auth =
                UsernamePasswordAuthenticationToken.authenticated("alice", "n/a", AuthorityUtils.NO_AUTHORITIES);
        auth.setDetails(token);
        return auth;
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0120"})
    void accessTokensAreDecidedByTheirScopesAsBefore() {
        for (MarketplaceReach reach : List.of(empty(), mapped())) {
            assertThat(reach.permits(pat(List.of("alpha"), List.of()), "alpha")).isTrue();
            assertThat(reach.permits(pat(List.of("alpha"), List.of()), "beta")).isFalse();
            assertThat(reach.permits(pat(List.of(), List.of()), "beta")).isTrue();
            assertThat(reach.permits(pat(List.of(), List.of("marketplaces:read")), "beta"))
                    .isFalse();
        }
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0120"})
    void underAnEmptyTableAnIdentityProviderTokenReadsEveryMarketplace() {
        MarketplaceReach reach = empty();
        assertThat(reach.permits(idp(Map.of()), "alpha")).isTrue();
        assertThat(reach.permits(idp(Map.of("groups", List.of("nobody"))), "beta"))
                .isTrue();
        assertThat(reach.permits(idp(Map.of()), CATALOG)).isTrue();
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0120"})
    void underATableAnIdentityProviderTokenReadsExactlyItsMappedMarketplaces() {
        MarketplaceReach reach = mapped();
        Authentication a = idp(Map.of("groups", List.of("other", "grp-a")));
        assertThat(reach.permits(a, "alpha")).isTrue();
        assertThat(reach.permits(a, "gamma")).isTrue();
        assertThat(reach.permits(a, "beta")).isFalse();
        assertThat(reach.permits(a, CATALOG)).isFalse();

        Authentication cat = idp(Map.of("groups", List.of("grp-cat")));
        assertThat(reach.permits(cat, CATALOG)).isTrue();
        assertThat(reach.permits(cat, "alpha")).isFalse();

        // A lone string is one value.
        assertThat(reach.permits(idp(Map.of("groups", "grp-a")), "alpha")).isTrue();
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0120"})
    void underATableAnythingButAnExactValueReadsNothing() {
        MarketplaceReach reach = mapped();
        for (Map<String, Object> claims : List.<Map<String, Object>>of(
                Map.of(),
                Map.of("groups", List.of()),
                Map.of("groups", List.of("nobody")),
                Map.of("groups", "grp-a "),
                Map.of("groups", List.of(" grp-a")),
                Map.of("groups", "GRP-A"),
                Map.of("groups", "grp-a,grp-cat"),
                Map.of("groups", 42),
                Map.of("groups", Map.of("grp-a", true)),
                Map.of("hasgroups", true),
                Map.of("_claim_names", Map.of("groups", "src1")),
                Map.of("roles", List.of("grp-a")))) {
            Authentication token = idp(claims);
            for (String marketplace : List.of("alpha", "beta", "gamma", CATALOG)) {
                assertThat(reach.permits(token, marketplace))
                        .as("%s on %s", claims, marketplace)
                        .isFalse();
            }
        }
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0120"})
    void aDottedClaimPathIsWalked() {
        MarketplaceReach reach = new MarketplaceReach(new IdpBearer(true, null, TABLE), "realm_access.roles");
        assertThat(reach.permits(idp(Map.of("realm_access", Map.of("roles", List.of("grp-a")))), "alpha"))
                .isTrue();
        assertThat(reach.permits(idp(Map.of("groups", List.of("grp-a"))), "alpha"))
                .isFalse();
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0120"})
    void everyOtherAuthenticationReadsNothing() {
        DefaultOidcUser user = new DefaultOidcUser(
                AuthorityUtils.NO_AUTHORITIES,
                new OidcIdToken(
                        "t",
                        Instant.EPOCH,
                        Instant.EPOCH.plusSeconds(60),
                        Map.of("sub", "alice", "groups", List.of("grp-a"))));
        List<Authentication> others = java.util.Arrays.asList(
                new OAuth2AuthenticationToken(user, user.getAuthorities(), "idp"),
                new AnonymousAuthenticationToken(
                        "k", "anonymous", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")),
                UsernamePasswordAuthenticationToken.authenticated("alice", "n/a", AuthorityUtils.NO_AUTHORITIES),
                null);
        for (MarketplaceReach reach : List.of(empty(), mapped())) {
            for (Authentication other : others) {
                assertThat(reach.permits(other, "alpha")).as("%s", other).isFalse();
            }
        }
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0120"})
    void aMalformedEntryRefusesConstructionNamingItsIndex() {
        for (MarketplaceMapping bad : java.util.Arrays.asList(
                new MarketplaceMapping(null, "alpha"),
                new MarketplaceMapping("", "alpha"),
                new MarketplaceMapping("  ", "alpha"),
                new MarketplaceMapping(" grp-a", "alpha"),
                new MarketplaceMapping("grp-a ", "alpha"),
                new MarketplaceMapping("grp-a", null),
                new MarketplaceMapping("grp-a", " "),
                new MarketplaceMapping("grp-a", "Alpha"),
                new MarketplaceMapping("grp-a", "al/pha"))) {
            List<MarketplaceMapping> table = new java.util.ArrayList<>(List.of(new MarketplaceMapping("ok", "alpha")));
            table.add(bad);
            assertThatThrownBy(() -> new MarketplaceReach(new IdpBearer(true, null, table), "groups"))
                    .as("%s", bad)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("skills-gateway.facade.idp-bearer.marketplaces[1]");
        }
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0120"})
    void aMalformedEntryRefusesConstructionEvenWhileTheCapabilityIsOff() {
        assertThatThrownBy(() -> new MarketplaceReach(
                        new IdpBearer(false, null, List.of(new MarketplaceMapping("grp-a ", "alpha"))), "groups"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("skills-gateway.facade.idp-bearer.marketplaces[0]");
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0120"})
    void theCatalogNameAndAnUnregisteredNameAreAccepted() {
        MarketplaceReach reach = new MarketplaceReach(
                new IdpBearer(
                        true,
                        null,
                        List.of(new MarketplaceMapping("g", "my-catalog"), new MarketplaceMapping("g", "not-yet"))),
                "groups");
        assertThat(reach.permits(idp(Map.of("groups", "g")), "my-catalog")).isTrue();
        assertThat(reach.permits(idp(Map.of("groups", "g")), "not-yet")).isTrue();
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0124"})
    void reachOfClaimsBoundsWhatASelfMintedTokenMayName() {
        assertThat(mapped().reachOf(Map.of("groups", List.of("grp-a"))))
                .hasValueSatisfying(reach -> assertThat(reach).containsExactlyInAnyOrder("alpha", "gamma"));
        assertThat(mapped().reachOf(Map.of()))
                .hasValueSatisfying(reach -> assertThat(reach).isEmpty());
        assertThat(empty().reachOf(Map.of("groups", List.of("grp-a")))).isEmpty();
    }
}
