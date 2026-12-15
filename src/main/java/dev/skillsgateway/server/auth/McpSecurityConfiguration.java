package dev.skillsgateway.server.auth;

import dev.skillsgateway.server.mcp.McpRoute;
import io.github.reqstool.annotations.Requirements;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * The MCP chain (GW_AUTH_0092, GW_AUTH_0093), present only while MCP is enabled: with it off,
 * {@code /mcp/**} falls through to the web chain as any unknown path does.
 */
@Configuration
@ConditionalOnProperty(prefix = "skills-gateway.mcp", name = "enabled", havingValue = "true")
public class McpSecurityConfiguration {

    /** Where RFC 9728 puts a resource's metadata: the resource's path after this prefix. */
    public static final String METADATA_PREFIX = "/.well-known/oauth-protected-resource";

    /**
     * Stateless, bearer only. No CSRF token, for the facade chain's reason: no session is created and no
     * cookie is honoured, so a forged cross-site request arrives unauthenticated. No Basic, no form, no
     * session: a client that sends anything but a bearer header is unauthenticated.
     */
    @Bean
    @Order(2)
    @Requirements({"GW_AUTH_0092", "GW_AUTH_0093"})
    public SecurityFilterChain mcpChain(
            HttpSecurity http,
            TokenService tokens,
            ObjectProvider<IdpBearerAuthenticationProvider> idpBearerAuthenticationProvider)
            throws Exception {
        IdpBearerAuthenticationProvider idp = idpBearerAuthenticationProvider.getIfAvailable();
        RequestMatcher metadata = new OrRequestMatcher(
                PathPatternRequestMatcher.withDefaults().matcher(METADATA_PREFIX + McpRoute.PATH),
                PathPatternRequestMatcher.withDefaults().matcher(METADATA_PREFIX + McpRoute.PATH + "/**"));
        RequestMatcher chain = new OrRequestMatcher(
                PathPatternRequestMatcher.withDefaults().matcher(McpRoute.PATH),
                PathPatternRequestMatcher.withDefaults().matcher(McpRoute.PATH + "/**"),
                metadata);
        // Exempts every request the chain matches, as the /hooks chain does.
        http.securityMatcher(chain)
                .csrf(csrf -> csrf.ignoringRequestMatchers(chain))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .addFilterBefore(
                        new McpBearerAuthenticationFilter(tokens, idp == null ? null : new ProviderManager(idp)),
                        AnonymousAuthenticationFilter.class)
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(metadata)
                        .permitAll()
                        .anyRequest()
                        .authenticated())
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, refused) -> challenge(request, response))
                        .accessDeniedHandler((request, response, denied) -> challenge(request, response)));
        return http.build();
    }

    /**
     * {@code 401} with a bearer challenge naming the route's protected resource metadata (GW_AUTH_0093),
     * and no body: the same answer for every refusal.
     */
    @Requirements({"GW_AUTH_0093"})
    private static void challenge(HttpServletRequest request, jakarta.servlet.http.HttpServletResponse response) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        McpRoute route = path.equals(McpRoute.PATH)
                ? McpRoute.GLOBAL
                : McpRoute.of(path.substring(McpRoute.PATH.length())).orElse(McpRoute.GLOBAL);
        String metadata =
                ServletUriComponentsBuilder.fromContextPath(request).build().toUriString()
                        + METADATA_PREFIX
                        + route.path();
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer resource_metadata=\"" + metadata + "\"");
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
    }
}
