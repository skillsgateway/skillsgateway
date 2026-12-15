package dev.skillsgateway.server.mcp;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.modern.server.McpRequestContext;

/** Request parameters, read strictly: anything that does not decode is refused, never defaulted. */
final class McpParams {

    private McpParams() {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Params(
            @JsonProperty("uri") String uri,
            @JsonProperty("cursor") String cursor) {}

    static Params decode(McpJsonMapper json, Object params, boolean uriRequired) {
        Params decoded;
        try {
            decoded = json.convertValue(params, Params.class);
        } catch (RuntimeException e) {
            throw McpException.invalidParams("Malformed params");
        }
        if (decoded == null) {
            // Params are optional on a method that needs nothing from them, such as a first page.
            decoded = new Params(null, null);
        }
        if (uriRequired && decoded.uri() == null) {
            throw McpException.invalidParams("params.uri is required");
        }
        return decoded;
    }

    /** What the front servlet established; a request without it is a server fault, refused. */
    static McpRequest request(McpRequestContext ctx) {
        if (ctx.transportContext().get(McpRequest.KEY) instanceof McpRequest request) {
            return request;
        }
        throw new IllegalStateException("an MCP request reached a feature without its route and credential");
    }
}
