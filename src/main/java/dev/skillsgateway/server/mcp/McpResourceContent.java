package dev.skillsgateway.server.mcp;

import dev.skillsgateway.server.ingestion.SkillLayout;
import io.modelcontextprotocol.modern.McpSchema;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;

/** A file as {@code resources/read} returns it: its MIME type, and text or a base64 blob (GW_FACADE_0037). */
final class McpResourceContent {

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

    private McpResourceContent() {}

    static String mimeType(String relative) {
        if (relative.equals(SkillLayout.SKILL_MD)) {
            return "text/markdown";
        }
        String name = relative.substring(relative.lastIndexOf('/') + 1);
        int dot = name.lastIndexOf('.');
        String type = dot < 0 ? null : MIME_TYPES.get(name.substring(dot + 1).toLowerCase(Locale.ROOT));
        return type != null ? type : "application/octet-stream";
    }

    /** The file as text when its bytes are text, else as a blob, so a client gets back the exact bytes. */
    static McpSchema.ResourceContents of(String uri, String relative, byte[] content) {
        String mimeType = mimeType(relative);
        return isText(content)
                ? McpSchema.TextResourceContents.builder(uri, new String(content, StandardCharsets.UTF_8))
                        .mimeType(mimeType)
                        .build()
                : McpSchema.BlobResourceContents.builder(
                                uri, Base64.getEncoder().encodeToString(content))
                        .mimeType(mimeType)
                        .build();
    }

    /**
     * Whether the content is well-formed UTF-8 with no NUL, so the text's bytes are the file's. Checked
     * through a small buffer, so validating a large file allocates nothing in proportion to it.
     */
    static boolean isText(byte[] content) {
        for (byte b : content) {
            if (b == 0) {
                return false;
            }
        }
        CharsetDecoder decoder = StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer in = ByteBuffer.wrap(content);
        CharBuffer out = CharBuffer.allocate(8 * 1024);
        while (true) {
            CoderResult result = decoder.decode(in, out, true);
            if (result.isError()) {
                return false;
            }
            if (result.isUnderflow()) {
                out.clear();
                return !decoder.flush(out).isError();
            }
            out.clear();
        }
    }
}
