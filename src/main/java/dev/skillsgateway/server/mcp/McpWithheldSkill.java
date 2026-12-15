package dev.skillsgateway.server.mcp;

import io.swagger.v3.oas.annotations.media.Schema;

/** A skill the MCP surface withholds, and why (GW_FACADE_0041). */
@Schema(description = "A skill withheld from MCP")
public record McpWithheldSkill(
        @Schema(description = "The marketplace the skill is in")
        String marketplace,

        @Schema(description = "The skill's directory name") String skill,

        @Schema(
                description = "Why it is withheld: over the extension's 512-file or 16 MiB limit, a frontmatter"
                        + " without a name and a description, a name that differs from the directory or breaks"
                        + " the naming rules, or a URI equal to, or a directory of, another served skill's",
                allowableValues = {
                    "too-many-files",
                    "too-large",
                    "name-mismatch",
                    "invalid-frontmatter",
                    "uri-collision"
                })
        String reason) {}
