package dev.skillsgateway.server.auth;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import dev.skillsgateway.server.admin.AdminAuditLogger;
import dev.skillsgateway.server.admin.RemovedHosting;
import dev.skillsgateway.server.persistence.AccessToken;
import io.github.reqstool.annotations.Requirements;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/tokens")
public class TokenController {

    /** Token events are not tied to a marketplace; the ledger column is NOT NULL. */
    private static final String NO_MARKETPLACE = "-";

    private final TokenService tokenService;
    private final AdminAuditLogger auditLogger;

    @Autowired
    private MarketplaceReach marketplaceReach;

    public TokenController(TokenService tokenService, AdminAuditLogger auditLogger) {
        this.tokenService = tokenService;
        this.auditLogger = auditLogger;
    }

    @Schema(description = "Token creation request")
    public record CreateTokenRequest(
            @Schema(description = "Human-readable token name", example = "ci-runner")
            String name,

            @Schema(
                    description = "Marketplace names (the catalog's name is valid) the token may"
                            + " fetch; empty or omitted grants every marketplace")
            List<String> scopes,

            @Schema(description = "Expiry; omitted means never, unless a max lifetime is configured")
            Instant expiresAt,

            @Schema(hidden = true) List<String> pushScopes) {}

    /** Never exposes the stored hash. */
    @Schema(description = "A token without its secret; the cleartext is only returned at creation")
    public record TokenView(
            @Schema(description = "Token id") long id,
            @Schema(description = "Token name") String name,
            @Schema(description = "Creation time") Instant createdAt,

            @Schema(description = "Revocation time, or null while active")
            Instant revokedAt,

            @Schema(description = "Marketplace scopes; empty grants every marketplace")
            List<String> scopes,

            @Schema(description = "Expiry, or null for a token that never expires")
            Instant expiresAt,

            @Schema(description = "The token this one replaced by rotation, or null")
            Long rotatedFrom,

            @Schema(
                    description = "Whether the credential was derived from a browser session rather than"
                            + " deliberately provisioned; its lifetime was the gateway's to set")
            boolean sessionDerived,

            @Schema(
                    description = "Named administrative API scopes this credential holds. Empty for every"
                            + " personal access token: reaching the control plane is a grant, never a"
                            + " baseline, so an empty list here means none rather than all.")
            List<String> apiScopes,

            @Schema(
                    description = "When the token most recently authenticated successfully, or null if it"
                            + " never has. Recorded at most once a minute, so it is approximate to that"
                            + " bound; the audit ledger is the exact, per-request record.")
            Instant lastUsedAt) {}

    /**
     * Nothing but the list (GW_AUTH_0087). An unknown field is refused while the body is read, rather than
     * ignored: this gateway's mapper ignores unknown properties, and {@code ignoreUnknown = false} only
     * means "no override", so the any-setter is what refuses. A class, not a record, for that reason.
     */
    @Schema(description = "Scope change request: the marketplaces the token may fetch, and nothing else")
    public static final class UpdateTokenScopesRequest {
        private List<String> scopes;
        private Boolean allMarketplaces;

        @Schema(
                description = "The complete, non-empty list of marketplace names (the catalog's name is valid)"
                        + " the token may fetch from now on. Give this or allMarketplaces, never both. An empty"
                        + " list is refused: it is not a way to say every marketplace.")
        public List<String> getScopes() {
            return scopes;
        }

        public void setScopes(List<String> scopes) {
            this.scopes = scopes;
        }

        @Schema(
                description = "`true` makes the token fetch every marketplace, however it was created. Give this"
                        + " or scopes, never both. Only `true` is accepted: to limit the token, list its"
                        + " marketplaces in scopes.")
        public Boolean getAllMarketplaces() {
            return allMarketplaces;
        }

        public void setAllMarketplaces(Boolean allMarketplaces) {
            this.allMarketplaces = allMarketplaces;
        }

        @JsonAnySetter
        void refuse(String field, Object ignored) {
            throw new TokenService.UnacceptedFieldException(field, "`scopes` or `allMarketplaces`");
        }
    }

    @Schema(description = "Session credential request: the lifetime is the gateway's, so there is no field for it")
    public record SessionCredentialRequest(
            @Schema(description = "Human-readable name", example = "laptop")
            String name,

            @Schema(
                    description = "Marketplace names to narrow the credential to; empty or omitted grants"
                            + " every marketplace, as for any fetch scope")
            List<String> scopes) {}

    @PostMapping("/session")
    @Requirements({"GW_AUTH_0018"})
    @Tag(name = "Tokens")
    @Operation(
            summary = "Mint a git credential from this session",
            description = "Issues a short-lived facade credential to the principal of the current browser"
                    + " session. Its lifetime is set by the gateway"
                    + " (`skills-gateway.tokens.session-ttl`) and cannot be chosen or extended by the"
                    + " caller — which is the whole difference between this and a personal access token."
                    + " It carries no publication authority, and is marked session-derived wherever it"
                    + " appears, including on the audit ledger. It is NOT revoked when the session ends:"
                    + " the lifetime is the control.")
    @ApiResponse(responseCode = "201", description = "Credential issued; the only response carrying the cleartext")
    @ApiResponse(responseCode = "422", description = "Unknown scope")
    public ResponseEntity<TokenService.IssuedToken> createSessionCredential(
            @RequestBody SessionCredentialRequest request, Authentication authentication) {
        TokenService.IssuedToken issued = tokenService.createSessionCredential(
                authentication.getName(),
                request == null ? null : request.name(),
                withinReach(
                        authentication, request == null || request.scopes() == null ? List.of() : request.scopes()));
        auditSession(authentication, issued);
        return ResponseEntity.status(HttpStatus.CREATED).body(issued);
    }

    @PostMapping
    @Requirements({"GW_AUTH_0009", "GW_AUTH_0090"})
    @Tag(name = "Tokens")
    @Operation(
            summary = "Create a token",
            description = "Issues a personal access token for the git facade. Optionally scoped to named"
                    + " marketplaces (unscoped grants all) and optionally expiring; the cleartext is returned"
                    + " exactly once. Creation is audit-logged with the token's name and scopes. A request"
                    + " that names push scopes is refused: the gateway no longer hosts marketplaces.")
    @ApiResponse(responseCode = "201", description = "Token issued; the only response carrying the cleartext")
    @ApiResponse(responseCode = "400", description = "The request asks for push scopes, which were removed")
    @ApiResponse(responseCode = "422", description = "Unknown scope, or lifetime beyond the configured cap")
    public ResponseEntity<TokenService.IssuedToken> create(
            @RequestBody CreateTokenRequest request, Authentication authentication) {
        if (request.pushScopes() != null && !request.pushScopes().isEmpty()) {
            throw RemovedHosting.refusal("a token with push scopes");
        }
        // Stored and repeated on the ledger.
        String name = request.name();
        if (name != null && (name.length() > 200 || name.chars().anyMatch(Character::isISOControl))) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "name must be at most 200 characters, with no control characters");
        }
        TokenService.IssuedToken issued = tokenService.create(
                authentication.getName(),
                request.name(),
                withinReach(authentication, request.scopes() == null ? List.of() : request.scopes()),
                request.expiresAt());
        audit(authentication, "token-created", issued.id(), issued.name(), issued.scopes());
        return ResponseEntity.status(HttpStatus.CREATED).body(issued);
    }

    @GetMapping
    @Requirements({"GW_AUTH_0031"})
    @Tag(name = "Tokens")
    @Operation(
            summary = "List your tokens",
            description = "Only the caller's own tokens, never any secret. Each carries `lastUsedAt` — when it"
                    + " most recently authenticated successfully, or null if it never has — which is what"
                    + " tells a live credential from a forgotten one.")
    public List<TokenView> list(Authentication authentication) {
        return tokenService.list(authentication.getName()).stream()
                .map(TokenController::view)
                .toList();
    }

    /** Refuses names the caller's claims do not reach, and spells out an unscoped request. */
    private List<String> withinReach(Authentication authentication, List<String> scopes) {
        if (!(authentication.getPrincipal() instanceof OidcUser user)) {
            return scopes;
        }
        Optional<Set<String>> reach = marketplaceReach.reachOf(user.getClaims());
        if (reach.isEmpty()) {
            return scopes;
        }
        List<String> effective = scopes.isEmpty() ? List.copyOf(reach.get()) : scopes;
        if (effective.isEmpty() || !reach.get().containsAll(effective)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "your sign-in does not reach every marketplace this token would read");
        }
        return effective;
    }

    @PostMapping("/{id}/rotate")
    @Requirements({"GW_AUTH_0008", "GW_AUTH_0009"})
    @Tag(name = "Tokens")
    @Operation(
            summary = "Rotate a token",
            description = "Issues a fresh secret with the identical grant — name, scopes, and the same expiry"
                    + " deadline — and revokes the old token first, so no moment has two live secrets. Only the"
                    + " owner may rotate, only a live token can be rotated, and the new cleartext is returned"
                    + " exactly once.")
    @ApiResponse(responseCode = "200", description = "Rotated; the only response carrying the new cleartext")
    @ApiResponse(responseCode = "404", description = "No such token of yours")
    @ApiResponse(responseCode = "409", description = "Token is revoked or expired; issue a new one instead")
    public ResponseEntity<TokenService.IssuedToken> rotate(@PathVariable long id, Authentication authentication) {
        return tokenService
                .rotate(id, authentication.getName())
                .map(issued -> {
                    audit(authentication, "token-rotated", issued.id(), issued.name(), issued.scopes());
                    return ResponseEntity.ok(issued);
                })
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @PatchMapping("/{id}")
    @Requirements({"GW_AUTH_0083", "GW_AUTH_0085", "GW_AUTH_0086", "GW_AUTH_0087"})
    @Tag(name = "Tokens")
    @Operation(
            summary = "Change the marketplaces a token fetches",
            description = "Replaces the marketplaces one of your live tokens may fetch, with either a non-empty"
                    + " `scopes` list or `allMarketplaces`: true, however the token was created. Narrowing is"
                    + " always allowed and every name is validated exactly as at creation. An empty list is"
                    + " refused, as is a body with neither field, with both, or with `allMarketplaces` false."
                    + " Only the scopes change: the secret, expiry, name and publication scopes are untouched,"
                    + " and a later rotation carries the scopes as changed here. Any other field is refused."
                    + " Audit-logged with the scopes before and after, every marketplace stated in words.")
    @ApiResponse(responseCode = "200", description = "Changed; the token as it now stands, never a secret")
    @ApiResponse(
            responseCode = "400",
            description = "A field other than `scopes` and `allMarketplaces`, neither of them, both, an empty"
                    + " `scopes` list, or `allMarketplaces` false; the message names the field to use")
    @ApiResponse(responseCode = "404", description = "No such token of yours")
    @ApiResponse(responseCode = "409", description = "The token is revoked or expired")
    @ApiResponse(responseCode = "422", description = "Unknown scope")
    public ResponseEntity<TokenView> updateScopes(
            @PathVariable long id, @RequestBody UpdateTokenScopesRequest request, Authentication authentication) {
        List<String> requested = requestedScopes(request);
        List<String> scopes = withinReach(authentication, requested == null ? List.of() : requested);
        if (scopes.isEmpty()) {
            scopes = requested;
        }
        return tokenService
                .updateScopes(id, authentication.getName(), scopes)
                .map(token -> ResponseEntity.ok(view(token)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * The scopes a scope-change body asks for, null meaning every marketplace (GW_AUTH_0083, GW_AUTH_0087).
     * Every marketplace is an explicit statement and never an empty list, so a client that built an
     * empty list by mistake is refused instead of widening the token, and each refusal names the field
     * to use.
     */
    private static List<String> requestedScopes(UpdateTokenScopesRequest request) {
        List<String> scopes = request == null ? null : request.getScopes();
        Boolean all = request == null ? null : request.getAllMarketplaces();
        if (scopes != null && all != null) {
            throw badRequest("state either `scopes` or `allMarketplaces`, not both");
        }
        if (all != null) {
            if (!all) {
                throw badRequest("`allMarketplaces` can only be true; to limit the token, list its marketplaces"
                        + " in `scopes`");
            }
            return null;
        }
        if (scopes == null) {
            throw badRequest("state either a non-empty `scopes` list or `allMarketplaces`: true");
        }
        if (scopes.isEmpty()) {
            throw badRequest("`scopes` must not be empty: to make the token fetch every marketplace, send"
                    + " `allMarketplaces`: true");
        }
        return scopes;
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    @DeleteMapping("/{id}")
    @Requirements({"GW_AUTH_0009"})
    @Tag(name = "Tokens")
    @Operation(summary = "Revoke a token", description = "Immediate and permanent; audit-logged.")
    @ApiResponse(responseCode = "204", description = "Revoked")
    @ApiResponse(responseCode = "404", description = "No such active token of yours")
    public ResponseEntity<Void> revoke(@PathVariable long id, Authentication authentication) {
        AccessToken token = tokenService.list(authentication.getName()).stream()
                .filter(candidate -> candidate.id() == id)
                .findFirst()
                .orElse(null);
        if (!tokenService.revoke(id, authentication.getName())) {
            return ResponseEntity.notFound().build();
        }
        audit(
                authentication,
                "token-revoked",
                id,
                token == null ? null : token.name(),
                token == null ? List.of() : token.scopeList());
        return ResponseEntity.noContent().build();
    }

    /** A session credential's ledger entry says so: the origin is what an auditor needs. */
    @Requirements({"GW_AUTH_0018"})
    private void auditSession(Authentication authentication, TokenService.IssuedToken issued) {
        String detail = "token %d '%s' scopes=%s session-derived expires=%s"
                .formatted(
                        issued.id(),
                        issued.name(),
                        issued.scopes().isEmpty() ? "all" : issued.scopes(),
                        issued.expiresAt());
        auditLogger.record(authentication.getName(), NO_MARKETPLACE, "token-created", null, detail);
    }

    /** Lifecycle entries carry the token's identity, name and scopes (GW_AUTH_0009). */
    private void audit(Authentication authentication, String event, long tokenId, String name, List<String> scopes) {
        String detail = "token %d '%s' scopes=%s".formatted(tokenId, name, scopes.isEmpty() ? "all" : scopes);
        auditLogger.record(authentication.getName(), NO_MARKETPLACE, event, null, detail);
    }

    static TokenView view(AccessToken token) {
        return new TokenView(
                token.id(),
                token.name(),
                token.createdAt(),
                token.revokedAt(),
                token.scopeList(),
                token.expiresAt(),
                token.rotatedFrom(),
                token.sessionDerived(),
                token.apiScopeList(),
                token.lastUsedAt());
    }

    @ExceptionHandler(TokenService.InvalidTokenRequestException.class)
    public ProblemDetail invalidRequest(TokenService.InvalidTokenRequestException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
    }

    /** A body naming a field the route does not own says so (GW_AUTH_0087); any other unreadable body is a plain 400. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail unreadable(HttpMessageNotReadableException e) {
        return TokenService.unreadableBody(e);
    }

    @ExceptionHandler(TokenService.TokenNotLiveException.class)
    public ProblemDetail notLive(TokenService.TokenNotLiveException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler(TokenService.TokenNotRotatableException.class)
    public ProblemDetail notRotatable(TokenService.TokenNotRotatableException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }
}
