package dev.skillsgateway.server.mcp;

import com.fasterxml.jackson.annotation.JsonValue;
import io.swagger.v3.oas.annotations.media.Schema;

/** Where an MCP setting's effective value for one marketplace came from (GW_FACADE_0039). */
@Schema(description = "Which setting decided an MCP setting's effective value")
public enum McpSettingSource {

    /** An override scoped to the marketplace. */
    MARKETPLACE,

    /** The global default, there being no override. */
    GLOBAL,

    /**
     * No setting at all: the built-in default, which is off, so turning MCP on serves nothing until an
     * administrator opts marketplaces in.
     */
    DEFAULT;

    /** Wire form: the lower-case name, as {@code ChainSource} does. */
    @JsonValue
    public String wire() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
