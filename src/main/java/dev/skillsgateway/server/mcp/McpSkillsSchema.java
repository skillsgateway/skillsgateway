package dev.skillsgateway.server.mcp;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import dev.skillsgateway.server.ingestion.SkillLayout;
import io.modelcontextprotocol.modern.McpSchema;
import java.util.List;
import java.util.Map;

/**
 * The Skills extension's wire types (SEP-2640, {@code io.modelcontextprotocol/skills}), as its
 * specification text defines them, until the SDK ships its own. Only the server writes them, so they
 * have no lenient reading to fail open.
 */
final class McpSkillsSchema {

    static final String EXTENSION_ID = "io.modelcontextprotocol/skills";

    static final String METHOD_SKILLS_LIST = "skills/list";
    static final String METHOD_SKILLS_GET = "skills/get";
    static final String METHOD_DIRECTORY_READ = "resources/directory/read";

    static final String DIRECTORY_MIME_TYPE = "inode/directory";

    /** The cache hints every result carries: a minute, for this credential only. A constant, not a setting. */
    static final long TTL_MS = 60_000L;

    static final McpSchema.CacheScope CACHE_SCOPE = McpSchema.CacheScope.PRIVATE;

    private McpSkillsSchema() {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record SkillResource(
            @JsonProperty("uri") String uri,
            @JsonProperty("digest") String digest,
            @JsonProperty("size") long size) {}

    /** A skill entry. {@code resources} is always the complete list; this server never answers "dynamic". */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Skill(
            @JsonProperty("uri") String uri,
            @JsonProperty("frontmatter") Map<String, Object> frontmatter,
            @JsonProperty("resources") List<SkillResource> resources) {

        /** The entry of a served skill whose URIs start with {@code base}. */
        static Skill of(String base, McpSkillIndex.Skill skill) {
            List<SkillResource> resources = skill.files().byPath().entrySet().stream()
                    .map(file -> new SkillResource(
                            base + "/" + file.getKey(),
                            file.getValue().digest(),
                            file.getValue().size()))
                    .toList();
            return new Skill(base + "/" + SkillLayout.SKILL_MD, skill.frontmatter(), resources);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ListSkillsResult(
            @JsonProperty("skills") List<Skill> skills,
            @JsonProperty("nextCursor") String nextCursor,
            @JsonProperty("ttlMs") Long ttlMs,
            @JsonProperty("cacheScope") McpSchema.CacheScope cacheScope,
            @JsonProperty("resultType") String resultType,
            @JsonProperty("_meta") Map<String, Object> meta)
            implements McpSchema.CacheableResult {

        ListSkillsResult(List<Skill> skills, String nextCursor) {
            this(skills, nextCursor, TTL_MS, CACHE_SCOPE, McpSchema.ResultType.COMPLETE, null);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record GetSkillResult(
            @JsonProperty("skill") Skill skill,
            @JsonProperty("ttlMs") Long ttlMs,
            @JsonProperty("cacheScope") McpSchema.CacheScope cacheScope,
            @JsonProperty("resultType") String resultType,
            @JsonProperty("_meta") Map<String, Object> meta)
            implements McpSchema.CacheableResult {

        GetSkillResult(Skill skill) {
            this(skill, TTL_MS, CACHE_SCOPE, McpSchema.ResultType.COMPLETE, null);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ReadDirectoryResult(
            @JsonProperty("resources") List<McpSchema.Resource> resources,
            @JsonProperty("nextCursor") String nextCursor,
            @JsonProperty("ttlMs") Long ttlMs,
            @JsonProperty("cacheScope") McpSchema.CacheScope cacheScope,
            @JsonProperty("resultType") String resultType,
            @JsonProperty("_meta") Map<String, Object> meta)
            implements McpSchema.CacheableResult {

        ReadDirectoryResult(List<McpSchema.Resource> resources, String nextCursor) {
            this(resources, nextCursor, TTL_MS, CACHE_SCOPE, McpSchema.ResultType.COMPLETE, null);
        }
    }
}
