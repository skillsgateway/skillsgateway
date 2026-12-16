package dev.skillsgateway.server.mcp;

import io.github.reqstool.annotations.Requirements;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.server.McpAsyncResponse;
import io.modelcontextprotocol.modern.server.McpFeature;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import java.util.Map;
import java.util.Set;
import reactor.core.publisher.Mono;

/**
 * The Skills extension's methods, {@code skills/list}, {@code skills/get} and
 * {@code resources/directory/read} (GW_FACADE_0037), advertised as the extension with directory reads.
 * The SDK has no Skills feature yet; when it ships one, this is replaced by it (#1068).
 */
@Requirements({"GW_FACADE_0037"})
class SkillsFeature implements McpFeature {

    private final McpSkillReader reader;
    private final McpJsonMapper json;

    SkillsFeature(McpSkillReader reader, McpJsonMapper json) {
        this.reader = reader;
        this.json = json;
    }

    @Override
    public Set<String> methods() {
        return Set.of(
                McpSkillsSchema.METHOD_SKILLS_LIST,
                McpSkillsSchema.METHOD_SKILLS_GET,
                McpSkillsSchema.METHOD_DIRECTORY_READ);
    }

    @Override
    public Mono<? extends McpAsyncResponse<? extends McpSchema.Result>> handle(McpRequestContext ctx, Object params) {
        // Synchronous by design: the transport handles a request on the container thread.
        return Mono.fromCallable(() -> McpAsyncResponse.<McpSchema.Result>result(answer(ctx, params)));
    }

    private McpSchema.Result answer(McpRequestContext ctx, Object params) {
        McpRequest request = McpParams.request(ctx);
        return switch (ctx.method()) {
            case McpSkillsSchema.METHOD_SKILLS_LIST ->
                reader.list(request, McpParams.decode(json, params, false).cursor());
            case McpSkillsSchema.METHOD_SKILLS_GET ->
                reader.get(request, McpParams.decode(json, params, true).uri());
            default -> {
                McpParams.Params decoded = McpParams.decode(json, params, true);
                yield reader.directory(request, decoded.uri(), decoded.cursor());
            }
        };
    }

    @Override
    public void capabilities(McpSchema.ServerCapabilities.Builder builder) {
        builder.extension(McpSkillsSchema.EXTENSION_ID, Map.of("directoryRead", true));
    }
}
