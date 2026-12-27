package dev.skillsgateway.server.vetting;

import dev.skillsgateway.server.persistence.FetchLogRepository;
import dev.skillsgateway.server.persistence.SnapshotNotFoundException;
import dev.skillsgateway.server.persistence.SweepLeaseRepository;
import dev.skillsgateway.server.roles.RoleService;
import io.github.reqstool.annotations.Requirements;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Re-vetting on demand, and the blast radius of a violation (GW_VETTING_0012, GW_VETTING_0016).
 *
 * <p>The manual endpoints exist for the case the scheduled sweep cannot serve: a scanner or
 * advisory feed has moved and the answer is wanted now, not at the next tick. The built-in
 * vetters have no external feed to subscribe to, so an operator calling these after updating a
 * vetter <em>is</em> the feed integration in v1; a webhook-triggered one is a follow-on.
 */
@RestController
@RequestMapping("/api/v1")
public class RevetController {

    private final RevetService revetService;
    private final RoleService roleService;

    private final Set<String> running = ConcurrentHashMap.newKeySet();

    /** How soon a marketplace may be re-vetted by request again: a pass runs every vetter over everything. */
    private static final Duration MANUAL_PASS_INTERVAL = Duration.ofMinutes(1);

    private final SweepLeaseRepository leases;

    public RevetController(RevetService revetService, RoleService roleService, SweepLeaseRepository leases) {
        this.leases = leases;
        this.revetService = revetService;
        this.roleService = roleService;
    }

    @PostMapping("/snapshots/{id}/revet")
    @Requirements({"GW_VETTING_0012", "GW_VETTING_0038"})
    @Tag(name = "Vetting")
    @Operation(
            summary = "Re-vet an approved snapshot, or refresh a held one's evidence, now",
            description = "Runs the vetting chain again over the snapshot's pinned content and records a new run"
                    + " with trigger revet-manual. If the run's effective outcome — after the waivers active"
                    + " right now — objects to the content, the violation is written to the ledger and announced"
                    + " as marketplace.snapshot.revet_violation. In enforce mode the snapshot is then revoked and its"
                    + " published refs are removed; in warn mode, the default, publication is untouched. A run"
                    + " that only blocks because a vetter errored or has not answered is recorded as"
                    + " inconclusive and never revokes anything.\n\nA **held** snapshot is refreshed rather"
                    + " than re-vetted (GW_VETTING_0038): the chain runs and the run is recorded, and that is all."
                    + " Nothing is published, so nothing is violated, announced or retracted, and the snapshot"
                    + " stays held. This is what makes a superseded-chain marking actionable — the next"
                    + " approval reads the new run. Rejected and revoked snapshots are still refused.")
    @ApiResponse(responseCode = "200", description = "The re-vetting run and what it concluded")
    @ApiResponse(responseCode = "404", description = "Snapshot not found")
    @ApiResponse(
            responseCode = "409",
            description = "The snapshot is rejected or revoked; only approved and held snapshots are re-vetted")
    public RevetService.RevetResult revetSnapshot(@PathVariable long id, Authentication authentication) {
        roleService.requireApproverOfSnapshot(authentication, id);
        return revetService.revetSnapshot(id, authentication.getName());
    }

    @PostMapping("/marketplaces/{name}/revet")
    @Requirements({"GW_VETTING_0012"})
    @Tag(name = "Vetting")
    @Operation(
            summary = "Re-vet every approved snapshot of a marketplace now",
            description = "Runs the vetting chain again over every live approved snapshot of the marketplace, one"
                    + " run each, and applies the configured re-vetting mode to each result. This is the"
                    + " operational answer to a vetter rule set or advisory feed that has just been updated.")
    @ApiResponse(responseCode = "200", description = "What the pass re-vetted and concluded")
    @ApiResponse(responseCode = "404", description = "Marketplace not found")
    @ApiResponse(
            responseCode = "409",
            description = "A pass of this marketplace is running, or ran by request within a minute")
    public RevetService.PassResult revetMarketplace(@PathVariable String name, Authentication authentication) {
        roleService.requireApprover(authentication, name);
        // A pass runs the whole chain over every approved snapshot, so requests must not stack up.
        if (!running.add(name)) {
            throw new IllegalStateException("a re-vetting pass of '%s' is already running".formatted(name));
        }
        try {
            Instant now = Instant.now();
            if (!leases.claim("revet-manual:" + name, "request", now.plus(MANUAL_PASS_INTERVAL), now)) {
                throw new IllegalStateException("'%s' was re-vetted by request less than a minute ago".formatted(name));
            }
            return revetService.revetMarketplace(name, authentication.getName());
        } finally {
            running.remove(name);
        }
    }

    @GetMapping("/snapshots/{id}/fetchers")
    @Requirements({"GW_VETTING_0016"})
    @Tag(name = "Vetting")
    @Operation(
            summary = "Who fetched this snapshot",
            description = "Every authenticated identity that received this snapshot's content through the git"
                    + " facade, with how many times and when it last did — the blast radius of a retroactive"
                    + " violation, answered from the append-only fetch ledger. Only pack transfers count: a ref"
                    + " advertisement means the client asked, not that it received anything. Approver of the"
                    + " snapshot's marketplace, or administrator: it names identities, so it is the same"
                    + " judgement as acting on the revocation it informs.")
    @ApiResponse(responseCode = "200", description = "The identities that fetched the snapshot's content")
    @ApiResponse(
            responseCode = "403",
            description = "The caller is neither an administrator nor an approver of the snapshot's marketplace")
    @ApiResponse(responseCode = "404", description = "Snapshot not found")
    public List<FetchLogRepository.Fetcher> fetchers(@PathVariable long id, Authentication authentication) {
        roleService.requireApproverOfSnapshot(authentication, id);
        return revetService.affected(id);
    }

    @ExceptionHandler(SnapshotNotFoundException.class)
    public ProblemDetail snapshotNotFound(SnapshotNotFoundException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    public ProblemDetail notApproved(IllegalStateException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail marketplaceNotFound(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }
}
