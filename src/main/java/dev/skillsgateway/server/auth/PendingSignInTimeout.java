package dev.skillsgateway.server.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Anyone can make the gateway store a session by asking to sign in, so one that never does is kept briefly. */
@Component
class PendingSignInTimeout extends OncePerRequestFilter {

    static final int PENDING_SECONDS = 600;

    private static final String PREVIOUS = PendingSignInTimeout.class.getName() + ".previous";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        chain.doFilter(request, response);
        HttpSession session = request.getSession(false);
        if (session == null) {
            return;
        }
        boolean signedIn =
                session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY) != null;
        Object previous = session.getAttribute(PREVIOUS);
        if (!signedIn && previous == null) {
            session.setAttribute(PREVIOUS, session.getMaxInactiveInterval());
            session.setMaxInactiveInterval(PENDING_SECONDS);
        } else if (signedIn && previous instanceof Integer interval) {
            session.setMaxInactiveInterval(interval);
            session.removeAttribute(PREVIOUS);
        }
    }
}
