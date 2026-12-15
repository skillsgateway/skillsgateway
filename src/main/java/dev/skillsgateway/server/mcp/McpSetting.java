package dev.skillsgateway.server.mcp;

import com.fasterxml.jackson.annotation.JsonValue;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Arrays;
import java.util.Locale;

/** The two independent MCP settings a marketplace resolves (GW_FACADE_0039). */
@Schema(description = "An MCP setting: the marketplace's own endpoint, or its listing on the global endpoint")
public enum McpSetting {

    /** Whether the marketplace is served on its own MCP endpoint. */
    ENDPOINT,

    /** Whether the marketplace is listed on the global MCP endpoint. */
    GLOBAL;

    /** Wire and stored form: the lower-case name, which is also the PostgreSQL enum label. */
    @JsonValue
    public String wire() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The setting a wire name denotes; an unknown one is an {@link IllegalArgumentException}. */
    public static McpSetting of(String value) {
        String wanted = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        for (McpSetting candidate : values()) {
            if (candidate.wire().equals(wanted)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("unknown setting '%s'; the known ones are %s"
                .formatted(value, Arrays.stream(values()).map(McpSetting::wire).toList()));
    }
}
