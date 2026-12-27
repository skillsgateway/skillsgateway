package dev.skillsgateway.server.auth;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.skillsgateway.server.admin.AdminAuditLogger;
import dev.skillsgateway.server.config.SkillsGatewayProperties;
import dev.skillsgateway.server.persistence.AccessToken;
import dev.skillsgateway.server.persistence.MarketplaceRepository;
import dev.skillsgateway.server.persistence.TokenRepository;
import io.github.reqstool.annotations.SVCs;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class MachineRotationCapTests {

    @Test
    @SVCs({"SVC_GW_AUTH_0123"})
    void a_credential_that_never_expires_is_not_rotated_under_a_cap() {
        TokenRepository tokens = mock(TokenRepository.class);
        SkillsGatewayProperties properties = mock(SkillsGatewayProperties.class, RETURNS_DEEP_STUBS);
        when(properties.tokens().maxTtl()).thenReturn(Duration.ofDays(30));
        AccessToken unlimited = new AccessToken(
                1,
                "ci",
                "ci",
                "hash",
                Instant.now(),
                null,
                List.of(),
                null,
                null,
                false,
                List.of("audit:read"),
                "root",
                null);
        when(tokens.findById(1)).thenReturn(Optional.of(unlimited));
        TokenService service =
                new TokenService(tokens, mock(MarketplaceRepository.class), properties, mock(AdminAuditLogger.class));

        assertThatThrownBy(() -> service.rotateMachineCredential(1))
                .isInstanceOf(TokenService.TokenNotRotatableException.class);
        verify(tokens, never()).revokeMachineReturning(anyLong());
    }
}
