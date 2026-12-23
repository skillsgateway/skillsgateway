package dev.skillsgateway.server.auth;

import io.github.reqstool.annotations.Requirements;
import java.util.Set;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Component;

/** The browser sessions in the shared session store, addressed by who is signed in to them. */
@Component
public class BrowserSessions {

    private final FindByIndexNameSessionRepository<? extends Session> sessions;

    public BrowserSessions(FindByIndexNameSessionRepository<? extends Session> sessions) {
        this.sessions = sessions;
    }

    /** Ends every session the principal is signed in to, on every replica; returns how many. */
    @Requirements({"GW_AUTH_0095"})
    public int endAllOf(String principal) {
        Set<String> ids = sessions.findByPrincipalName(principal).keySet();
        ids.forEach(sessions::deleteById);
        return ids.size();
    }
}
