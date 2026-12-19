package dev.skillsgateway.server.facade;

import dev.skillsgateway.server.auth.IdpBearerAuthentication;
import dev.skillsgateway.server.observability.GatewayMetrics;
import dev.skillsgateway.server.persistence.AccessToken;
import dev.skillsgateway.server.persistence.ActorType;
import dev.skillsgateway.server.persistence.CredentialKind;
import dev.skillsgateway.server.persistence.FetchLogRepository;
import io.github.reqstool.annotations.Requirements;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
public class FetchAuditHook {

    private final FetchLogRepository fetchLogRepository;
    private final GatewayMetrics metrics;

    public FetchAuditHook(FetchLogRepository fetchLogRepository, GatewayMetrics metrics) {
        this.fetchLogRepository = fetchLogRepository;
        this.metrics = metrics;
    }

    /**
     * Facade entries carry the id of the token that authenticated them (GW_AUTH_0009): a principal
     * with several tokens is several distinct credentials, and a leak trace needs to know which
     * one fetched.
     */
    @Requirements({"GW_AUDIT_0001", "GW_AUTH_0009", "GW_AUDIT_0007", "GW_AUTH_0041"})
    public void record(String source, String principal, String marketplace, String event, String ref, String sha) {
        AccessToken token = currentToken();
        fetchLogRepository.append(
                source,
                principal,
                marketplace,
                event,
                ref,
                sha,
                null,
                token == null ? null : token.id(),
                actorType(token),
                credentialKind());
        // Counter only (GW_OBSERVABILITY_0003), tagged by the closed event vocabulary — never by marketplace,
        // SHA or principal; those dimensions live in the ledger and the adoption API.
        metrics.facadeFetch(event);
    }

    /**
     * An MCP read (GW_AUDIT_0011), attributed to the authentication the MCP chain established and passed
     * here explicitly rather than read from the thread. The entry is written before the answer is, as a
     * pack's is; {@code detail} names the skill and the file.
     */
    @Requirements({"GW_AUDIT_0011", "GW_AUTH_0009", "GW_AUDIT_0007", "GW_AUTH_0041"})
    public void recordMcpRead(
            String source,
            Authentication authentication,
            String marketplace,
            String event,
            String ref,
            String sha,
            String detail) {
        Authentication authenticated = authenticated(authentication);
        AccessToken token = tokenOf(authenticated);
        fetchLogRepository.append(
                source,
                authenticated == null ? null : authenticated.getName(),
                marketplace,
                event,
                ref,
                sha,
                detail,
                token == null ? null : token.id(),
                actorType(token),
                credentialKindOf(authenticated));
        metrics.facadeFetch(event);
    }

    /**
     * What kind of actor a facade fetch was (GW_AUDIT_0007), typed by the credential that authenticated
     * it: a credential holding any administrative scope writes {@code machine}, anything else
     * writes {@code human}.
     *
     * <p>This is imperfect and the imperfection is deliberate rather than overlooked. Most rows
     * in this table are facade fetches, and many of the tokens behind them sit in continuous
     * integration today; those still record as {@code human}. But the credential's shape is the
     * only distinction the data actually supports, and inventing a better-sounding guess would
     * put a lie in the one column whose whole purpose is honesty about who acted.
     */
    @Requirements({"GW_AUDIT_0007"})
    private static ActorType actorType(AccessToken token) {
        return token != null && token.machineCredential() ? ActorType.MACHINE : ActorType.HUMAN;
    }

    /**
     * Which kind of credential authenticated this request (GW_AUTH_0041), or {@code null} when none
     * did — the honest value for an entry the gateway wrote about itself.
     *
     * <p>Read from the authentication rather than from the absence of a token id, because that
     * absence already means two other things. The two kinds are mutually exclusive by
     * construction: a PAT arrives over Basic and carries its row as the authentication's details;
     * an identity-provider token arrives over Bearer and carries none.
     */
    @Requirements({"GW_AUTH_0041"})
    public CredentialKind credentialKind() {
        return credentialKindOf(current());
    }

    private static CredentialKind credentialKindOf(Authentication authentication) {
        if (authentication == null) {
            return null;
        }
        if (authentication.getDetails() instanceof AccessToken) {
            return CredentialKind.PAT;
        }
        return authentication instanceof IdpBearerAuthentication ? CredentialKind.IDP : null;
    }

    /** Name of the authenticated principal, or {@code null} when absent or anonymous. */
    public String currentPrincipal() {
        Authentication authentication = current();
        return authentication == null ? null : authentication.getName();
    }

    /** What authenticated this request, or {@code null} when nothing did or it was anonymous. */
    public Authentication currentAuthentication() {
        return current();
    }

    /** The access token that authenticated this request, or {@code null} when none did. */
    public AccessToken currentToken() {
        return tokenOf(current());
    }

    private static AccessToken tokenOf(Authentication authentication) {
        return authentication != null && authentication.getDetails() instanceof AccessToken token ? token : null;
    }

    private static Authentication current() {
        return authenticated(SecurityContextHolder.getContext().getAuthentication());
    }

    private static Authentication authenticated(Authentication authentication) {
        if (authentication == null
                || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            return null;
        }
        return authentication;
    }
}
