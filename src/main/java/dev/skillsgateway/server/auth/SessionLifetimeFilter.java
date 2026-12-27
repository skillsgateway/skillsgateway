package dev.skillsgateway.server.auth;

import io.github.reqstool.annotations.Requirements;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Ends a signed-in session that has reached its absolute lifetime, however active it is. The store
 * expires only idle sessions, and the roles read from the identity provider's claims at sign-in live
 * as long as the session does. Runs before the security context is loaded, so the request that finds
 * the session too old is already anonymous. Deliberately not a bean: it belongs to one chain.
 */
class SessionLifetimeFilter extends OncePerRequestFilter {

    private final Duration maxLifetime;

    SessionLifetimeFilter(Duration maxLifetime) {
        this.maxLifetime = maxLifetime;
    }

    @Override
    @Requirements({"GW_AUTH_0096"})
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        HttpSession session = request.getSession(false);
        if (session != null
                && session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY) != null
                && Instant.ofEpochMilli(session.getCreationTime())
                        .plus(maxLifetime)
                        .isBefore(Instant.now())) {
            session.invalidate();
        }
        chain.doFilter(request, response);
    }
}
