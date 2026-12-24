package dev.skillsgateway.server.mcp;

import dev.skillsgateway.server.facade.FetchAuditHook;
import dev.skillsgateway.server.observability.GatewayMetrics;
import dev.skillsgateway.server.persistence.MarketplaceName;
import io.github.reqstool.annotations.Requirements;
import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.modern.McpSchema;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The answers of the Skills extension's methods and of {@code resources/read} (GW_FACADE_0037,
 * GW_FACADE_0038), each from the marketplaces {@link McpAccess} lets the request see and nothing else,
 * and each read on the ledger before it is answered (GW_AUDIT_0011).
 */
class McpSkillReader {

    static final String EVENT_LIST = "mcp-list";
    static final String EVENT_GET = "mcp-get";
    static final String EVENT_LOAD = "mcp-load";
    static final String EVENT_READ = "mcp-read";
    static final String EVENT_DIRECTORY = "mcp-directory";

    /** The ledger's marketplace for an entry that names none. */
    static final String NO_MARKETPLACE = "-";

    static final int SKILLS_PAGE = 100;
    static final int DIRECTORY_PAGE = 500;

    private final McpAccess access;
    private final McpSkillIndexes indexes;
    private final FetchAuditHook ledger;
    private final GatewayMetrics metrics;
    private final McpReadBudget budget;

    McpSkillReader(
            McpAccess access,
            McpSkillIndexes indexes,
            FetchAuditHook ledger,
            GatewayMetrics metrics,
            McpReadBudget budget) {
        this.access = access;
        this.indexes = indexes;
        this.ledger = ledger;
        this.metrics = metrics;
        this.budget = budget;
    }

    /** One skill of a listing, with the marketplace it is served from. */
    private record Listed(McpSkillIndexes.Served served, McpSkillIndex.Skill skill) {}

    @Requirements({"GW_FACADE_0037", "GW_FACADE_0038", "GW_AUDIT_0011"})
    McpSkillsSchema.ListSkillsResult list(McpRequest request, String cursor) {
        McpCursor.Offset offset = McpCursor.decode(cursor);
        List<McpSkillIndexes.Served> visible = access.visible(request);
        List<Listed> all = new ArrayList<>();
        visible.forEach(served -> served.index().skills().forEach(skill -> all.add(new Listed(served, skill))));
        McpPage<Listed> page = McpPage.of(all, offset, SKILLS_PAGE);

        Set<McpSkillIndexes.Served> listed = new LinkedHashSet<>();
        page.items().forEach(item -> listed.add(item.served()));
        // A marketplace route's listing is one read of that marketplace, empty or not.
        if (!request.route().global()) {
            listed.addAll(visible);
        }
        listed.forEach(served -> record(request, served, EVENT_LIST, null));
        if (listed.isEmpty() && request.route().global()) {
            // A global listing that named no marketplace was still served, so it is still on the ledger.
            record(request, NO_MARKETPLACE, null, EVENT_LIST, null);
        }
        return new McpSkillsSchema.ListSkillsResult(
                page.items().stream()
                        .map(item -> McpSkillsSchema.Skill.of(
                                base(request.route(), item.served(), item.skill()), item.skill()))
                        .toList(),
                page.nextCursor());
    }

    @Requirements({"GW_FACADE_0037", "GW_AUDIT_0011"})
    McpSkillsSchema.GetSkillResult get(McpRequest request, String uri) {
        McpTarget target = locate(request, uri)
                .filter(McpTarget::isSkillMd)
                .orElseThrow(() -> unknown("No skill is served at " + uri, uri));
        record(request, target.served(), EVENT_GET, target.detail());
        return new McpSkillsSchema.GetSkillResult(McpSkillsSchema.Skill.of(target.base(), target.skill()));
    }

    /**
     * A file's content. The ledger entry is written once the read's share of the budget is given back,
     * so how long the ledger takes does not hold heap other reads are waiting for. A read that finds the
     * served commit moved since it located the file locates it again in the commit served now, once,
     * rather than refusing a file an approval did not change.
     */
    @Requirements({"GW_FACADE_0037", "GW_AUDIT_0011", "GW_OBSERVABILITY_0009"})
    McpSchema.ReadResourceResult read(McpRequest request, String uri) {
        for (int attempt = 0; attempt < 2; attempt++) {
            McpTarget target = locate(request, uri).orElseThrow(() -> unknownResource(uri));
            McpSkillIndex.SkillFile file = target.file().orElseThrow(() -> unknownResource(uri));
            McpSchema.ReadResourceResult result;
            McpReadBudget.Lease lease = budget.acquire(principal(request), file.size());
            boolean kept = false;
            try {
                Optional<byte[]> content = indexes.read(target.served(), file);
                if (content.isEmpty()) {
                    continue;
                }
                result = McpSchema.ReadResourceResult.builder(
                                List.of(McpResourceContent.of(uri, target.relative(), content.get())))
                        .ttlMs(McpSkillsSchema.TTL_MS)
                        .cacheScope(McpSkillsSchema.CACHE_SCOPE)
                        .build();
                // The front servlet releases it once the response is written.
                kept = request.held().add(lease);
            } finally {
                if (!kept) {
                    lease.close();
                }
            }
            boolean load = target.isSkillMd();
            record(request, target.served(), load ? EVENT_LOAD : EVENT_READ, target.detail());
            if (load) {
                metrics.mcpLoad(request.route().kind());
            }
            return result;
        }
        throw unknownResource(uri);
    }

    @Requirements({"GW_FACADE_0037", "GW_AUDIT_0011"})
    McpSkillsSchema.ReadDirectoryResult directory(McpRequest request, String uri, String cursor) {
        McpCursor.Offset offset = McpCursor.decode(cursor);
        McpTarget target = locate(request, uri)
                .filter(McpTarget::isDirectory)
                .orElseThrow(() -> unknown("No directory is served at " + uri, uri));
        List<McpSchema.Resource> children = new ArrayList<>();
        for (McpSkillFiles.Child child : target.skill().files().children(target.relative())) {
            children.add(resource(target, target.childPath(child.name()), child.name(), child.directory()));
        }
        record(request, target.served(), EVENT_DIRECTORY, target.detail());
        McpPage<McpSchema.Resource> page = McpPage.of(children, offset, DIRECTORY_PAGE);
        return new McpSkillsSchema.ReadDirectoryResult(page.items(), page.nextCursor());
    }

    /** One child of a directory. The skill's own SKILL.md is named and described by its frontmatter. */
    private static McpSchema.Resource resource(McpTarget target, String relative, String name, boolean directory) {
        boolean skillMd = McpSkillFiles.isSkillMd(relative);
        McpSchema.Resource.Builder resource = McpSchema.Resource.builder(
                target.uri(relative), skillMd ? target.skill().name() : name);
        if (skillMd) {
            resource.description(target.skill().description());
        }
        if (directory) {
            resource.mimeType(McpSkillsSchema.DIRECTORY_MIME_TYPE);
        } else {
            resource.mimeType(McpResourceContent.mimeType(relative))
                    .size(target.skill().files().get(relative).orElseThrow().size());
        }
        return resource.build();
    }

    /**
     * The skill a URI names among the marketplaces the request may see. On the global route the first
     * segment names the marketplace; it is matched against that set, never used to open anything.
     */
    @Requirements({"GW_FACADE_0037", "GW_FACADE_0038", "GW_AUTH_0092"})
    private Optional<McpTarget> locate(McpRequest request, String uri) {
        Optional<List<String>> parsed = McpUris.segments(uri);
        if (parsed.isEmpty()) {
            return Optional.empty();
        }
        List<String> segments = parsed.get();
        Optional<McpSkillIndexes.Served> served;
        List<String> rest;
        if (request.route().global()) {
            if (segments.size() < 2 || !MarketplaceName.isValid(segments.getFirst())) {
                return Optional.empty();
            }
            served = access.one(request, segments.getFirst());
            rest = segments.subList(1, segments.size());
        } else {
            served = access.one(request, request.route().marketplace());
            rest = segments;
        }
        return served.flatMap(found -> found.index()
                .locate(rest)
                .map(located -> new McpTarget(found, located, base(request.route(), found, located.skill()))));
    }

    private static String base(McpRoute route, McpSkillIndexes.Served served, McpSkillIndex.Skill skill) {
        return McpUris.SCHEME + (route.global() ? served.marketplace() + "/" : "") + skill.path();
    }

    /** Whose share of the read budget a read takes: the authenticated identity. */
    private static String principal(McpRequest request) {
        return request.authentication() == null
                ? NO_MARKETPLACE
                : request.authentication().getName();
    }

    private void record(McpRequest request, McpSkillIndexes.Served served, String event, String detail) {
        record(request, served.marketplace(), served.upstream(), event, detail);
    }

    private void record(McpRequest request, String marketplace, String sha, String event, String detail) {
        ledger.recordMcpRead(
                request.source(),
                request.authentication(),
                marketplace,
                event,
                request.route().path(),
                sha,
                detail);
    }

    /** Out of scope, switched off, withheld, not served or absent: one answer for all of them. */
    private static McpException unknown(String message, String uri) {
        return McpException.invalidParams(message, Map.of("uri", uri));
    }

    private static McpException unknownResource(String uri) {
        return unknown("Unknown resource: " + uri, uri);
    }
}
