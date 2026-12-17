package dev.skillsgateway.server.mcp;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * One MCP settings change addressed to several marketplaces (GW_FACADE_0040). The action arrives as a
 * string and is parsed by the service, so an unknown one is 422 and not a 400 from Jackson.
 */
@Schema(description = "One MCP settings change addressed to several marketplaces")
public record McpBulkChange(
        @Schema(description = "The marketplaces the change applies to; each is attempted independently")
        List<String> marketplaces,

        @Schema(
                description = "Which change to make",
                allowableValues = {"set-endpoint", "set-global", "clear"})
        String action,

        @Schema(description = "For set-endpoint and set-global: the value to set")
        Boolean value,

        // No allowableValues: on a list field the annotation constrains the container, not the element.
        @Schema(description = "For clear: which overrides to remove, any of endpoint and global; both when omitted")
        List<String> settings,

        @Schema(description = "Note recorded with every change and on every ledger entry the request causes")
        String reason) {

    /** What a bulk request does. */
    public enum Action {
        SET_ENDPOINT("set-endpoint"),
        SET_GLOBAL("set-global"),
        CLEAR("clear");

        private final String wire;

        Action(String wire) {
            this.wire = wire;
        }

        public String wire() {
            return wire;
        }

        public static Action of(String value) {
            String wanted = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
            for (Action candidate : values()) {
                if (candidate.wire.equals(wanted)) {
                    return candidate;
                }
            }
            throw new IllegalArgumentException("unknown action '%s'; the known ones are %s"
                    .formatted(value, Arrays.stream(values()).map(Action::wire).toList()));
        }
    }
}
