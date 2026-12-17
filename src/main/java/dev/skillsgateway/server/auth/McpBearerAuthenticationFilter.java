package dev.skillsgateway.server.auth;

import io.github.reqstool.annotations.Requirements;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The MCP surface's only way in (GW_AUTH_0092): an {@code Authorization: Bearer} header holding a gateway
 * access token, or, where the facade accepts them, an identity-provider token validated by the facade's
 * own provider. Nothing else is read for identity.
 *
 * <p>Every refusal leaves the context empty, so a revoked, expired, malformed or foreign credential, a
 * machine credential and no credential at all get the one challenge the chain's entry point writes.
 * Nothing is kept past the request.
 */
public class McpBearerAuthenticationFilter extends OncePerRequestFilter {

    private final TokenService tokens;

    /** The facade's identity-provider provider, or {@code null} where identity-provider tokens are off. */
    private final AuthenticationManager identityProvider;

    public McpBearerAuthenticationFilter(TokenService tokens, AuthenticationManager identityProvider) {
        this.tokens = tokens;
        this.identityProvider = identityProvider;
    }

    @Override
    @Requirements({"GW_AUTH_0092"})
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String secret = FacadeBearerAuthenticationFilter.bearerValue(request);
        if (secret == null) {
            // No credential: the request stays unauthenticated and reaches the chain's own 401. An
            // empty one is refused by authenticate() like any other credential it cannot verify.
            chain.doFilter(request, response);
            return;
        }
        Authentication authenticated = authenticate(secret);
        if (authenticated == null) {
            chain.doFilter(request, response);
            return;
        }
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authenticated);
        SecurityContextHolder.setContext(context);
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    /**
     * The authentication a credential earns, or {@code null}. A gateway token is never offered to the
     * identity provider, and anything else never to the token table.
     */
    @Requirements({"GW_AUTH_0092", "GW_AUTH_0031"})
    private Authentication authenticate(String secret) {
        if (secret.startsWith(TokenService.TOKEN_PREFIX)) {
            return tokens.authenticate(secret)
                    // A machine credential reads nothing over MCP, so it is refused as no credential is.
                    .filter(token -> !token.machineCredential())
                    .map(token -> {
                        UsernamePasswordAuthenticationToken authentication =
                                UsernamePasswordAuthenticationToken.authenticated(
                                        token.principal(), "n/a", List.of(new SimpleGrantedAuthority("ROLE_GIT")));
                        authentication.setDetails(token);
                        tokens.recordUse(token);
                        return (Authentication) authentication;
                    })
                    .orElse(null);
        }
        if (identityProvider == null) {
            return null;
        }
        try {
            return identityProvider.authenticate(new IdpBearerCredentials(secret));
        } catch (AuthenticationException e) {
            return null;
        }
    }
}
