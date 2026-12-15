package dev.skillsgateway.server.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.modern.McpException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Request parameters as the features decode them (GW_FACADE_0037). */
class McpParamsTests {

    private static final McpJsonMapper JSON =
            new JacksonMcpJsonMapper(JsonMapper.builder().build());

    @Test
    void params_are_optional_where_nothing_is_required_and_refused_where_a_uri_is() {
        assertThat(McpParams.decode(JSON, null, false))
                .as("a list method's params are optional: no params is the first page")
                .isEqualTo(new McpParams.Params(null, null));
        assertThat(McpParams.decode(JSON, Map.of("cursor", "c"), false).cursor())
                .isEqualTo("c");

        for (Object params : new Object[] {null, Map.of(), Map.of("cursor", "c")}) {
            assertThatThrownBy(() -> McpParams.decode(JSON, params, true))
                    .as("%s", params)
                    .isInstanceOf(McpException.class)
                    .hasMessageContaining("params.uri is required");
        }
        assertThatThrownBy(() -> McpParams.decode(JSON, Map.of("uri", Map.of()), true))
                .isInstanceOf(McpException.class)
                .hasMessageContaining("Malformed params");
    }
}
