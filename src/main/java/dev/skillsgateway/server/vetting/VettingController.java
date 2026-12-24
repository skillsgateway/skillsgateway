package dev.skillsgateway.server.vetting;

import dev.skillsgateway.server.approval.VettingOverrideRecord;
import dev.skillsgateway.server.approval.VettingOverrideRepository;
import dev.skillsgateway.server.persistence.Snapshot;
import dev.skillsgateway.server.persistence.SnapshotNotFoundException;
import dev.skillsgateway.server.persistence.SnapshotRepository;
import dev.skillsgateway.server.roles.RoleService;
import io.github.reqstool.annotations.Requirements;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The reviewer's evidence: what the vetting chain concluded about a snapshot, why, and which of
 * those findings an accepted risk is currently suppressing.
 */
@RestController
@RequestMapping("/api/v1")
public class VettingController {

    private final RoleService roleService;
    private final VettingService vettingService;
    private final WaiverService waiverService;
    private final SnapshotRepository snapshotRepository;
    private final VettingOverrideRepository overrideRepository;

    public VettingController(
            VettingService vettingService,
            WaiverService waiverService,
            SnapshotRepository snapshotRepository,
            VettingOverrideRepository overrideRepository,
            RoleService roleService) {
        this.roleService = roleService;
        this.vettingService = vettingService;
        this.waiverService = waiverService;
        this.snapshotRepository = snapshotRepository;
        this.overrideRepository = overrideRepository;
    }

    @Schema(description = "A vetter configured in the vetting chain")
    public record VetterView(
            @Schema(description = "Stable vetter name") String name,
            @Schema(description = "Position in the chain") int order,

            @Schema(description = "What the vetter looks for, and what it cannot see")
            String description,

            @Schema(description = "Identity of the rule set the vetter currently carries (GW_VETTING_0012)")
            String version,

            @Schema(
                    description = "Whether the verdict is delegated to an operator-configured external service, so"
                            + " that a verdict the gateway did not reach itself never reads as one that it did")
            boolean external) {}

    @Schema(description = "A snapshot's latest vetting chain run, the waivers over it, and the chain that produced it")
    public record VettingView(
            @Schema(description = "Snapshot id") long snapshotId,

            @Schema(
                    description = "The effective outcome, which is what gates approval: the run's verdicts with"
                            + " every waived finding removed. `clear_with_waivers` means nothing objects any more"
                            + " only because an active waiver is suppressing a finding. A snapshot with no run"
                            + " is blocked.",
                    allowableValues = {"clear", "clear_with_waivers", "blocked"})
            VettingChain.Outcome outcome,

            @Schema(
                    description = "What the vetters themselves concluded, before any waiver was applied",
                    allowableValues = {"clear", "blocked"})
            VettingChain.Outcome recordedOutcome,

            @Schema(description = "The latest run with its verdicts and findings, or null if the chain never ran")
            VettingRepository.Run run,

            @Schema(
                    description =
                            "Findings an active waiver is currently suppressing, keyed by vetter, rule and location")
            List<WaiverEvaluation.Suppression> suppressed,

            @Schema(description = "Blocking findings that no active waiver covers; the waivers approval still needs")
            List<WaiverEvaluation.UncoveredFinding> uncovered,

            @Schema(
                    description = "Waivers of this snapshot's marketplace whose rule appears in this run, active"
                            + " and lapsed alike, so an expired acceptance stays visible")
            List<WaiverController.WaiverView> waivers,

            @Schema(description = "The vetters configured in the chain, in the order they run")
            List<VetterView> vetters,

            @Schema(
                    description = "Present when an administrator approved this snapshot over a blocked vetting"
                            + " outcome (GW_VETTING_0028); its presence is what surfaces the override so it is never"
                            + " indistinguishable from a clean approval. Null otherwise.")
            VettingOverrideRecord override,

            @Schema(
                    description = "Whether the run above was produced by the chain this marketplace runs now"
                            + " (GW_VETTING_0038). Enabling a vetter re-runs nothing, so a snapshot still at"
                            + " the approval gate can carry evidence a newly enabled vetter never produced;"
                            + " this says so rather than leaving it silent. It gates nothing — approval is"
                            + " not refused for it.")
            ChainStaleness chainStaleness) {}

    @GetMapping("/snapshots/{id}/vetting")
    @Requirements({"GW_VETTING_0001", "GW_VETTING_0002", "GW_VETTING_0008", "GW_VETTING_0038"})
    @Tag(name = "Vetting")
    @Operation(
            summary = "Snapshot vetting verdicts",
            description = "The snapshot's latest vetting chain run: each vetter's verdict in chain order,"
                    + " the findings behind it, the waivers currently suppressing any of them, and the"
                    + " fail-closed effective aggregate that gates approval. A snapshot the chain has never run"
                    + " against reports a blocked outcome and no run.")
    @ApiResponse(responseCode = "200", description = "The latest chain run and the configured chain")
    @ApiResponse(responseCode = "404", description = "Snapshot not found")
    public VettingView vetting(@PathVariable long id, Authentication authentication) {
        Snapshot snapshot = snapshotRepository.findById(id).orElseThrow(() -> new SnapshotNotFoundException(id));
        List<VetterView> vetters = vettingService.vetters(snapshot.marketplaceId()).stream()
                .map(vetter -> new VetterView(
                        vetter.name(),
                        vetter.order(),
                        vetter.description(),
                        vetter.version(),
                        vetter instanceof ExternalVettingConnector))
                .toList();
        VettingRepository.Run run = vettingService.latestRun(id).orElse(null);
        // Evaluated here rather than read from a column: the effective outcome is a function of
        // the run and the waivers active at this instant, so an expired waiver stops suppressing
        // on this very request without anything having had to run in the background (GW_VETTING_0009).
        WaiverEvaluation.Effect effect = waiverService.evaluate(snapshot);
        List<Waiver> waivers = waiverService.forSnapshot(snapshot);
        List<String> rulesInRun = run == null
                ? List.of()
                : run.verdicts().stream()
                        .flatMap(verdict -> verdict.findings().stream())
                        .map(Finding::id)
                        .distinct()
                        .toList();
        List<WaiverController.WaiverView> relevant = waivers.stream()
                .filter(waiver -> rulesInRun.contains(waiver.ruleId()))
                .map(WaiverController.WaiverView::of)
                .toList();
        VettingOverrideRecord override = overrideRepository.findBySnapshot(id).orElse(null);
        // Derived here, like the effective outcome above, rather than read from a column: a stored
        // marker would be wrong the moment the chain changed again (GW_VETTING_0038).
        ChainStaleness staleness = vettingService.chainStaleness(snapshot);
        // The chain's settings are administration; only those who decide on the snapshot see them.
        try {
            roleService.requireApproverOfSnapshot(authentication, id);
        } catch (AccessDeniedException e) {
            staleness = new ChainStaleness(staleness.state(), null, null);
        }
        return new VettingView(
                id,
                effect.outcome(),
                effect.recordedOutcome(),
                run,
                effect.suppressions(),
                effect.uncovered(),
                relevant,
                vetters,
                override,
                staleness);
    }

    @ExceptionHandler(SnapshotNotFoundException.class)
    public ProblemDetail snapshotNotFound(SnapshotNotFoundException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }
}
