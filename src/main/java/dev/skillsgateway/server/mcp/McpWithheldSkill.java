package dev.skillsgateway.server.mcp;

import io.swagger.v3.oas.annotations.media.Schema;

/** A skill the MCP surface withholds, and why (GW_FACADE_0041). */
@Schema(description = "A skill withheld from MCP")
public record McpWithheldSkill(
        @Schema(description = "The marketplace the skill is in")
        String marketplace,

        @Schema(description = "The skill's name") String skill,

        @Schema(
                description = "Why it is withheld",
                allowableValues = {"too-many-files", "too-large", "name-mismatch"})
        String reason) {}
