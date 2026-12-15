package dev.skillsgateway.server.mcp;

import dev.skillsgateway.server.auth.McpSecurityConfiguration;
import dev.skillsgateway.server.config.SkillsGatewayProperties;
import io.github.reqstool.annotations.Requirements;
import io.swagger.v3.oas.annotations.Hidden;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * OAuth 2.0 Protected Resource Metadata (RFC 9728) for the MCP endpoints (GW_AUTH_0093). It names the
 * endpoint as the resource, and the configured identity provider as the authorization server only where
 * the facade accepts its tokens. Without one the metadata says nothing about where a token comes from:
 * gateway access tokens are documented, not discovered.
 *
 * <p>Not part of the REST API, so not in its document.
 */
@Hidden
@RestController
@ConditionalOnProperty(prefix = "skills-gateway.mcp", name = "enabled", havingValue = "true")
public class McpProtectedResourceController {

    /** The registration id {@code application.yaml} fixes for the identity provider. */
    private static final String REGISTRATION_ID = "idp";

    private final SkillsGatewayProperties properties;
    private final ObjectProvider<ClientRegistrationRepository> registrations;

    public McpProtectedResourceController(
            SkillsGatewayProperties properties, ObjectProvider<ClientRegistrationRepository> registrations) {
        this.properties = properties;
        this.registrations = registrations;
    }

    @GetMapping(McpSecurityConfiguration.METADATA_PREFIX + McpRoute.PATH)
    @Requirements({"GW_AUTH_0093"})
    public Map<String, Object> global() {
        return metadata(McpRoute.GLOBAL);
    }

    /** Answered for any name a marketplace could have, so the metadata tells nobody which ones exist. */
    @GetMapping(McpSecurityConfiguration.METADATA_PREFIX + McpRoute.PATH + "/{marketplace}")
    @Requirements({"GW_AUTH_0093"})
    public Map<String, Object> marketplace(@PathVariable String marketplace) {
        return metadata(
                McpRoute.of("/" + marketplace).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)));
    }

    private Map<String, Object> metadata(McpRoute route) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put(
                "resource",
                ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString() + route.path());
        if (properties.facade().idpBearer().enabled()) {
            metadata.put(
                    "authorization_servers", List.of(properties.oidc().issuer().trim()));
            ClientRegistrationRepository repository = registrations.getIfAvailable();
            ClientRegistration registration =
                    repository == null ? null : repository.findByRegistrationId(REGISTRATION_ID);
            if (registration != null && !registration.getScopes().isEmpty()) {
                metadata.put("scopes_supported", List.copyOf(registration.getScopes()));
            }
        }
        metadata.put("bearer_methods_supported", List.of("header"));
        return metadata;
    }
}
