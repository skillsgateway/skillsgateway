package dev.skillsgateway.server.mcp;

import io.github.reqstool.annotations.Requirements;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.server.McpAsyncResponse;
import io.modelcontextprotocol.modern.server.McpFeature;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import java.util.List;
import java.util.Set;
import reactor.core.publisher.Mono;

/**
 * Skill files as resources (GW_FACADE_0037): {@code resources/read} serves them, and the listings are
 * empty pages because skills are enumerated by {@code skills/list}, not as plain resources. Advertises
 * the {@code resources} capability the extension requires. Replaced with the SDK's own Skills support
 * when it ships (#1068).
 */
@Requirements({"GW_FACADE_0037"})
class SkillResourcesFeature implements McpFeature {

    private final McpSkillReader reader;
    private final McpJsonMapper json;

    SkillResourcesFeature(McpSkillReader reader, McpJsonMapper json) {
        this.reader = reader;
        this.json = json;
    }

    @Override
    public Set<String> methods() {
        return Set.of(
                McpSchema.METHOD_RESOURCES_READ,
                McpSchema.METHOD_RESOURCES_LIST,
                McpSchema.METHOD_RESOURCES_TEMPLATES_LIST);
    }

    @Override
    public Mono<? extends McpAsyncResponse<? extends McpSchema.Result>> handle(McpRequestContext ctx, Object params) {
        return Mono.fromCallable(() -> McpAsyncResponse.<McpSchema.Result>result(answer(ctx, params)));
    }

    private McpSchema.Result answer(McpRequestContext ctx, Object params) {
        McpRequest request = McpParams.request(ctx);
        return switch (ctx.method()) {
            case McpSchema.METHOD_RESOURCES_READ ->
                reader.read(request, McpParams.decode(json, params, true).uri());
            case McpSchema.METHOD_RESOURCES_LIST ->
                McpSchema.ListResourcesResult.builder(List.of())
                        .ttlMs(McpSkillsSchema.TTL_MS)
                        .cacheScope(McpSkillsSchema.CACHE_SCOPE)
                        .build();
            default ->
                McpSchema.ListResourceTemplatesResult.builder(List.of())
                        .ttlMs(McpSkillsSchema.TTL_MS)
                        .cacheScope(McpSkillsSchema.CACHE_SCOPE)
                        .build();
        };
    }

    @Override
    public void capabilities(McpSchema.ServerCapabilities.Builder builder) {
        builder.resources(false, false);
    }
}
