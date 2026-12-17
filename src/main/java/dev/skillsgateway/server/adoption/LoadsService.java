package dev.skillsgateway.server.adoption;

import dev.skillsgateway.server.persistence.FetchLogRepository;
import dev.skillsgateway.server.persistence.FetchLogRepository.SkillLoads;
import io.github.reqstool.annotations.Requirements;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * Skill loads over MCP per skill and window (GW_OBSERVABILITY_0010), from the ledger's {@code mcp-load}
 * entries and nothing a client reported. Separate from {@link AdoptionService}, whose constructor
 * ClientTelemetryBoundaryTests pins; it reads no identity, so the report cannot name one.
 */
@Service
@Requirements({"GW_OBSERVABILITY_0010", "GW_OBSERVABILITY_0008"})
public class LoadsService {

    static final String STATEMENT = "Skill loads over MCP: how many times a skill's SKILL.md was read through the"
            + " gateway's MCP endpoint in the window, counted from the ledger. Shown beside presence, not as it.";

    static final List<String> CAVEATS = List.of(
            "A lower bound: clients cache what they loaded, so repeated use of a loaded skill is not counted.",
            "It can over-count: some hosts read every skill when they import a server, whether or not it is used.",
            "It measures retrieval, not adherence: a loaded skill may never have been followed.",
            "It does not see git consumers: skills delivered through the git facade are reported as presence.",
            "It counts only what the ledger still holds: where the ledger trim's maximum age is shorter than the"
                    + " window, older loads are already gone and are not counted.");

    private final FetchLogRepository fetchLogRepository;

    public LoadsService(FetchLogRepository fetchLogRepository) {
        this.fetchLogRepository = fetchLogRepository;
    }

    public LoadsReport loads(int days) {
        Instant since = Instant.now().minus(Duration.ofDays(days));
        List<SkillLoads> skills = fetchLogRepository.mcpLoadsSince(since);
        return new LoadsReport("loads", STATEMENT, CAVEATS, days, skills);
    }

    @Schema(name = "LoadsReport", description = "Skill loads over MCP in a window, with the caveats that qualify them")
    public record LoadsReport(
            @Schema(description = "Always \"loads\": what this figure measures")
            String measure,

            @Schema(description = "What the numbers are") String statement,

            @Schema(description = "Four statements the figure must be read with")
            List<String> caveats,

            @Schema(description = "The window in days, after clamping")
            int days,

            @Schema(description = "Per skill, in the window")
            List<SkillLoads> skills) {}
}
