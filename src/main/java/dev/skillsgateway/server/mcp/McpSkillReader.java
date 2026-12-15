package dev.skillsgateway.server.mcp;

import dev.skillsgateway.server.facade.FetchAuditHook;
import dev.skillsgateway.server.observability.GatewayMetrics;
import dev.skillsgateway.server.persistence.MarketplaceName;
import io.github.reqstool.annotations.Requirements;
import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.modern.McpSchema;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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

    private static final Map<String, String> MIME_TYPES = Map.ofEntries(
            Map.entry("md", "text/markdown"),
            Map.entry("markdown", "text/markdown"),
            Map.entry("txt", "text/plain"),
            Map.entry("json", "application/json"),
            Map.entry("yaml", "application/yaml"),
            Map.entry("yml", "application/yaml"),
            Map.entry("xml", "application/xml"),
            Map.entry("html", "text/html"),
            Map.entry("css", "text/css"),
            Map.entry("csv", "text/csv"),
            Map.entry("js", "text/javascript"),
            Map.entry("mjs", "text/javascript"),
            Map.entry("ts", "text/x-typescript"),
            Map.entry("py", "text/x-python"),
            Map.entry("sh", "text/x-shellscript"),
            Map.entry("png", "image/png"),
            Map.entry("jpg", "image/jpeg"),
            Map.entry("jpeg", "image/jpeg"),
            Map.entry("gif", "image/gif"),
            Map.entry("svg", "image/svg+xml"),
            Map.entry("pdf", "application/pdf"));

    private final McpAccess access;
    private final McpSkillIndexes indexes;
    private final FetchAuditHook ledger;
    private final GatewayMetrics metrics;

    McpSkillReader(McpAccess access, McpSkillIndexes indexes, FetchAuditHook ledger, GatewayMetrics metrics) {
        this.access = access;
        this.indexes = indexes;
        this.ledger = ledger;
        this.metrics = metrics;
    }

    /** A skill a URI named, with where it is served and the path within it. */
    private record Target(McpSkillIndexes.Served served, McpSkillIndex.Skill skill, String relative, String base) {

        String uri(String relative) {
            return relative.isEmpty() ? base : base + "/" + relative;
        }
    }

    @Requirements({"GW_FACADE_0037", "GW_FACADE_0038", "GW_AUDIT_0011"})
    McpSkillsSchema.ListSkillsResult list(McpRequest request, String cursor) {
        int offset = McpCursor.decode(cursor);
        List<McpSkillsSchema.Skill> page = new ArrayList<>();
        Set<McpSkillIndexes.Served> listed = new LinkedHashSet<>();
        int position = 0;
        boolean more = false;
        List<McpSkillIndexes.Served> visible = access.visible(request);
        for (McpSkillIndexes.Served served : visible) {
            for (McpSkillIndex.Skill skill : served.index().skills()) {
                if (position >= offset && page.size() < SKILLS_PAGE) {
                    page.add(entry(base(request.route(), served, skill), skill));
                    listed.add(served);
                } else if (position >= offset) {
                    more = true;
                }
                position++;
            }
        }
        // A marketplace route's listing is one read of that marketplace, empty or not.
        if (!request.route().global()) {
            listed.addAll(visible);
        }
        for (McpSkillIndexes.Served served : listed) {
            record(request, served, EVENT_LIST, null);
        }
        if (listed.isEmpty()) {
            // A global listing that named no marketplace was still served, so it is still on the ledger.
            ledger.recordMcpRead(
                    request.source(),
                    request.authentication(),
                    NO_MARKETPLACE,
                    EVENT_LIST,
                    request.route().path(),
                    null,
                    null);
        }
        return new McpSkillsSchema.ListSkillsResult(page, more ? McpCursor.encode(offset + page.size()) : null);
    }

    @Requirements({"GW_FACADE_0037", "GW_AUDIT_0011"})
    McpSkillsSchema.GetSkillResult get(McpRequest request, String uri) {
        Target target = locate(request, uri)
                .filter(found -> found.relative().equals(McpSkillIndex.SKILL_MD))
                .orElseThrow(() -> unknown("No skill is served at " + uri, uri));
        record(request, target.served(), EVENT_GET, detail(target.skill(), McpSkillIndex.SKILL_MD));
        return new McpSkillsSchema.GetSkillResult(entry(target.base(), target.skill()));
    }

    @Requirements({"GW_FACADE_0037", "GW_AUDIT_0011", "GW_OBSERVABILITY_0009"})
    McpSchema.ReadResourceResult read(McpRequest request, String uri) {
        Target target = locate(request, uri).orElseThrow(() -> unknownResource(uri));
        McpSkillIndex.SkillFile file = target.skill().files().get(target.relative());
        if (file == null) {
            throw unknownResource(uri);
        }
        byte[] content = indexes.read(target.served(), file).orElseThrow(() -> unknownResource(uri));
        boolean load = target.relative().equals(McpSkillIndex.SKILL_MD);
        record(request, target.served(), load ? EVENT_LOAD : EVENT_READ, detail(target.skill(), target.relative()));
        if (load) {
            metrics.mcpLoad(request.route().kind());
        }
        String mimeType = mimeType(target.relative());
        String text = text(content);
        McpSchema.ResourceContents contents = text != null
                ? McpSchema.TextResourceContents.builder(uri, text)
                        .mimeType(mimeType)
                        .build()
                : McpSchema.BlobResourceContents.builder(
                                uri, Base64.getEncoder().encodeToString(content))
                        .mimeType(mimeType)
                        .build();
        return McpSchema.ReadResourceResult.builder(List.of(contents))
                .ttlMs(McpSkillsSchema.TTL_MS)
                .cacheScope(McpSkillsSchema.CACHE_SCOPE)
                .build();
    }

    @Requirements({"GW_FACADE_0037", "GW_AUDIT_0011"})
    McpSkillsSchema.ReadDirectoryResult directory(McpRequest request, String uri, String cursor) {
        int offset = McpCursor.decode(cursor);
        Target target = locate(request, uri)
                .filter(found -> found.skill().isDirectory(found.relative()))
                .orElseThrow(() -> unknown("No directory is served at " + uri, uri));
        List<McpSchema.Resource> children = new ArrayList<>();
        for (Map.Entry<String, Boolean> child :
                target.skill().children(target.relative()).entrySet()) {
            String relative = target.relative().isEmpty() ? child.getKey() : target.relative() + "/" + child.getKey();
            // The skill's own SKILL.md is named and described by its frontmatter, as the extension asks.
            boolean skillMd = relative.equals(McpSkillIndex.SKILL_MD);
            McpSchema.Resource.Builder resource = McpSchema.Resource.builder(
                    target.uri(relative),
                    skillMd ? (String) target.skill().frontmatter().get("name") : child.getKey());
            if (skillMd) {
                resource.description((String) target.skill().frontmatter().get("description"));
            }
            if (child.getValue()) {
                resource.mimeType(McpSkillsSchema.DIRECTORY_MIME_TYPE);
            } else {
                resource.mimeType(mimeType(relative))
                        .size(target.skill().files().get(relative).size());
            }
            children.add(resource.build());
        }
        record(
                request,
                target.served(),
                EVENT_DIRECTORY,
                detail(target.skill(), target.relative().isEmpty() ? "." : target.relative()));
        int end = Math.min(children.size(), offset + DIRECTORY_PAGE);
        List<McpSchema.Resource> page = offset >= children.size() ? List.of() : children.subList(offset, end);
        return new McpSkillsSchema.ReadDirectoryResult(
                List.copyOf(page), end < children.size() ? McpCursor.encode(end) : null);
    }

    /**
     * The skill a URI names among the marketplaces the request may see. On the global route the first
     * segment names the marketplace; it is matched against that set, never used to open anything.
     */
    @Requirements({"GW_FACADE_0037", "GW_FACADE_0038", "GW_AUTH_0092"})
    private Optional<Target> locate(McpRequest request, String uri) {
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
                .map(located -> new Target(
                        found, located.skill(), located.relative(), base(request.route(), found, located.skill()))));
    }

    private static String base(McpRoute route, McpSkillIndexes.Served served, McpSkillIndex.Skill skill) {
        return McpUris.SCHEME + (route.global() ? served.marketplace() + "/" : "") + skill.path();
    }

    private static McpSkillsSchema.Skill entry(String base, McpSkillIndex.Skill skill) {
        List<McpSkillsSchema.SkillResource> resources = skill.files().entrySet().stream()
                .map(file -> new McpSkillsSchema.SkillResource(
                        base + "/" + file.getKey(),
                        file.getValue().digest(),
                        file.getValue().size()))
                .toList();
        return new McpSkillsSchema.Skill(base + "/" + McpSkillIndex.SKILL_MD, skill.frontmatter(), resources);
    }

    private void record(McpRequest request, McpSkillIndexes.Served served, String event, String detail) {
        ledger.recordMcpRead(
                request.source(),
                request.authentication(),
                served.marketplace(),
                event,
                request.route().path(),
                served.sha(),
                detail);
    }

    private static String detail(McpSkillIndex.Skill skill, String path) {
        return "skill=" + skill.path() + " path=" + path;
    }

    /** Out of scope, switched off, withheld, not served or absent: one answer for all of them. */
    private static McpException unknown(String message, String uri) {
        return McpException.invalidParams(message, Map.of("uri", uri));
    }

    private static McpException unknownResource(String uri) {
        return unknown("Unknown resource: " + uri, uri);
    }

    static String mimeType(String relative) {
        if (relative.equals(McpSkillIndex.SKILL_MD)) {
            return "text/markdown";
        }
        String name = relative.substring(relative.lastIndexOf('/') + 1);
        int dot = name.lastIndexOf('.');
        String type = dot < 0 ? null : MIME_TYPES.get(name.substring(dot + 1).toLowerCase(Locale.ROOT));
        return type != null ? type : "application/octet-stream";
    }

    /** The content as text when it is well-formed UTF-8 with no NUL, so the text's bytes are the file's. */
    private static String text(byte[] content) {
        for (byte b : content) {
            if (b == 0) {
                return null;
            }
        }
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content))
                    .toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }
}
