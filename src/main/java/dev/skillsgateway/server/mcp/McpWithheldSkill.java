package dev.skillsgateway.server.mcp;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A skill the MCP surface withholds, and why (GW_FACADE_0041). The reasons are defined here once: the
 * policy that decides them and the published schema both name these constants.
 */
@Schema(description = "A skill withheld from MCP")
public record McpWithheldSkill(
        @Schema(description = "The skill's directory name") String skill,

        @Schema(
                description = "Why it is withheld: over the extension's 512-file or 16 MiB limit, a frontmatter"
                        + " without a name and a description or that cannot be written as JSON, a name that"
                        + " differs from the directory or breaks the naming rules, a skill past the commit's limit of"
                        + " 1000 skills or 256 MiB of files, or a URI equal to, or a"
                        + " directory of, another served skill's, or a file whose name no skill URI can carry",
                allowableValues = {
                    TOO_MANY_FILES,
                    TOO_LARGE,
                    NAME_MISMATCH,
                    INVALID_FRONTMATTER,
                    URI_COLLISION,
                    INVALID_PATH,
                    INDEX_LIMIT
                })
        String reason) {

    public static final String TOO_MANY_FILES = "too-many-files";
    public static final String TOO_LARGE = "too-large";
    public static final String NAME_MISMATCH = "name-mismatch";
    public static final String INVALID_FRONTMATTER = "invalid-frontmatter";
    public static final String URI_COLLISION = "uri-collision";
    public static final String INVALID_PATH = "invalid-path";
    public static final String INDEX_LIMIT = "index-limit";
}
