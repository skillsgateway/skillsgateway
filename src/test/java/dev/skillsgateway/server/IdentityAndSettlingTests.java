package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.skillsgateway.server.persistence.FetchLogRepository;
import dev.skillsgateway.server.roles.RoleService;
import io.github.reqstool.annotations.SVCs;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class IdentityAndSettlingTests extends AbstractGatewayTest {

    @Autowired
    private RoleService roleService;

    @Autowired
    private FetchLogRepository ledger;

    @Autowired
    private PlatformTransactionManager transactions;

    private static OAuth2AuthenticationToken signedIn(String name, String subject) {
        var authorities = List.of(new SimpleGrantedAuthority("OIDC_USER"));
        var idToken = new OidcIdToken(
                "token",
                Instant.now(),
                Instant.now().plusSeconds(60),
                Map.of("sub", subject, "iss", "https://idp.test", "preferred_username", name));
        return new OAuth2AuthenticationToken(
                new DefaultOidcUser(authorities, idToken, "preferred_username"), authorities, "idp");
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0125"})
    void a_name_passed_to_another_subject_brings_no_role_until_granted_again() {
        String name = uniqueName("renamed");
        roleService.grant(name, "auditor", null, "root");
        assertThat(roleService.effectiveRoles(signedIn(name, "first"))).isNotEmpty();

        assertThat(roleService.effectiveRoles(signedIn(name, "second"))).isEmpty();
        assertThat(roleService.effectiveRoles(signedIn(name, "first"))).isNotEmpty();

        roleService.grant(name, "admin", null, "root");
        assertThat(roleService.effectiveRoles(signedIn(name, "second"))).isNotEmpty();
    }

    /** A writer that has taken a sequence and not committed must hold the export back. */
    @Test
    void the_export_position_does_not_pass_an_uncommitted_entry() {
        new TransactionTemplate(transactions).executeWithoutResult(open -> {
            ledger.append("test", "writer", "settling", "info-refs", null, null);
            var seen = java.util.concurrent.CompletableFuture.supplyAsync(ledger::settledMaxId)
                    .join();
            assertThat(seen).isEmpty();
        });
        assertThat(ledger.settledMaxId()).hasValue(ledger.maxId());
    }

    @Test
    void a_marketplace_is_not_re_vetted_twice_in_a_row_by_request() throws Exception {
        Registered registered = registerAndIngest(uniqueName("revetrate"), createUpstream(DEFAULT_MANIFEST));
        String name = registered.marketplace().name();
        String approver = uniqueName("approver");
        roleService.grant(approver, "approver", name, "root");
        var login = oidcLogin().idToken(token -> token.subject(approver));

        mockMvc.perform(post("/api/v1/marketplaces/{name}/revet", name)
                        .with(login)
                        .with(csrf()))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/marketplaces/{name}/revet", name)
                        .with(login)
                        .with(csrf()))
                .andExpect(status().isConflict());
    }
}
