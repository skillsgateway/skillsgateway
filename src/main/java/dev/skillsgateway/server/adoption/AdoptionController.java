package dev.skillsgateway.server.adoption;

import dev.skillsgateway.server.roles.RoleService;
import io.github.reqstool.annotations.Requirements;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The adoption reporting surface (GW_OBSERVABILITY_0001, GW_OBSERVABILITY_0002, GW_OBSERVABILITY_0006): read-only,
 * derived entirely from the fetch ledger, the served tips and the served commit trees. Every read
 * enumerates identities off the ledger, so each is gated exactly like the ledger itself (auditor
 * or admin).
 */
@RestController
@RequestMapping("/api/v1/adoption")
public class AdoptionController {

    private static final int DEFAULT_WINDOW_DAYS = 30;
    private static final int MAX_WINDOW_DAYS = 365;

    private final AdoptionService adoptionService;
    private final LoadsService loadsService;
    private final RoleService roleService;

    public AdoptionController(AdoptionService adoptionService, LoadsService loadsService, RoleService roleService) {
        this.adoptionService = adoptionService;
        this.loadsService = loadsService;
        this.roleService = roleService;
    }

    @GetMapping
    @Requirements({"GW_OBSERVABILITY_0001"})
    @Tag(name = "Adoption")
    @Operation(
            summary = "Adoption report over the fetch ledger",
            description = "Per marketplace: content-transferring fetches in the window, distinct fetching"
                    + " identities, the most recent fetch, and the per-snapshot-SHA breakdown with each SHA"
                    + " marked current against the served tip. Attribution is by authenticated identity as"
                    + " the ledger records it — the gateway has no team concept. Out-of-range windows are"
                    + " clamped to 1..365 days.")
    @ApiResponse(responseCode = "200", description = "The adoption report, one entry per fetched marketplace")
    public List<AdoptionService.MarketplaceAdoption> adoption(
            @Parameter(description = "Report window in days, default 30, clamped to 1..365")
                    @RequestParam(required = false, defaultValue = "" + DEFAULT_WINDOW_DAYS)
                    int days,
            Authentication authentication) {
        roleService.requireAuditor(authentication);
        return adoptionService.adoption(Math.clamp(days, 1, MAX_WINDOW_DAYS));
    }

    @GetMapping("/staleness")
    @Requirements({"GW_OBSERVABILITY_0002"})
    @Tag(name = "Adoption")
    @Operation(
            summary = "Identities not on the served tip",
            description = "Every identity whose most recent content-transferring fetch of a marketplace"
                    + " received a SHA that is not the currently served tip. A null servedSha means the"
                    + " marketplace stopped serving entirely (revoked or unpublished) — the identity holds"
                    + " retracted content. The report states facts, not verdicts: an identity may be pinned"
                    + " to an old SHA on purpose.")
    @ApiResponse(responseCode = "200", description = "The stale identities, window-free")
    public List<AdoptionService.StaleIdentity> staleness(Authentication authentication) {
        roleService.requireAuditor(authentication);
        return adoptionService.staleness();
    }

    @GetMapping("/presence")
    @Requirements({"GW_OBSERVABILITY_0006", "GW_OBSERVABILITY_0007"})
    @Tag(name = "Adoption")
    @Operation(
            summary = "Which identities hold which served skills",
            description = "Per (marketplace, plugin, skill) in any snapshot the facade delivered: the identities"
                    + " whose latest fetch received a snapshot containing it, and the snapshots that delivered it"
                    + " over what span. Presence, not invocation: a git fetch transfers a whole snapshot, so every"
                    + " skill in one snapshot shares its identity count. Snapshots whose content can no longer be"
                    + " resolved are listed under unresolved, never dropped. Window-free; names of the holders of"
                    + " one snapshot are at GET /api/v1/snapshots/{id}/fetchers.")
    @ApiResponse(responseCode = "200", description = "The presence report")
    public AdoptionService.PresenceReport presence(
            @Parameter(
                            description = "Leave out identities whose latest fetch predates this instant (ISO-8601);"
                                    + " omitted means all time")
                    @RequestParam(required = false)
                    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
                    Instant since,
            Authentication authentication) {
        roleService.requireAuditor(authentication);
        return adoptionService.presence(since);
    }

    @GetMapping("/loads")
    @Requirements({"GW_OBSERVABILITY_0010"})
    @Tag(name = "Adoption")
    @Operation(
            summary = "Skill loads over MCP",
            description = "Per (marketplace, skill): reads of the skill's SKILL.md over MCP in the window, from"
                    + " the ledger only, with no identity. A lower bound (clients cache), possibly an over-count"
                    + " (hosts that read every skill at import), retrieval and not adherence, and blind to git"
                    + " consumers, counted from what the ledger still holds; the response carries those caveats."
                    + " Out-of-range windows are clamped to 1..365 days.")
    @ApiResponse(responseCode = "200", description = "The loads report")
    public LoadsService.LoadsReport loads(
            @Parameter(description = "Report window in days, default 30, clamped to 1..365")
                    @RequestParam(required = false, defaultValue = "" + DEFAULT_WINDOW_DAYS)
                    int days,
            Authentication authentication) {
        roleService.requireAuditor(authentication);
        return loadsService.loads(Math.clamp(days, 1, MAX_WINDOW_DAYS));
    }
}
