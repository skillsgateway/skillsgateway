package dev.skillsgateway.server.mcp;

import io.modelcontextprotocol.modern.McpException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** An opaque page cursor: the offset into a sorted listing. A cursor this server did not write is refused. */
final class McpCursor {

    private static final String PREFIX = "o:";

    private McpCursor() {}

    /** A decoded cursor: where in the listing a page starts. */
    record Offset(int value) {}

    static String encode(int offset) {
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString((PREFIX + offset).getBytes(StandardCharsets.US_ASCII));
    }

    /** The offset a cursor names; {@code 0} for none. */
    static Offset decode(String cursor) {
        if (cursor == null) {
            return new Offset(0);
        }
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.US_ASCII);
            if (decoded.startsWith(PREFIX)) {
                int offset = Integer.parseInt(decoded.substring(PREFIX.length()));
                if (offset >= 0) {
                    return new Offset(offset);
                }
            }
        } catch (IllegalArgumentException e) {
            // Not base64, or not a number: refused below like any other cursor this server did not write.
        }
        throw McpException.invalidParams("Invalid cursor");
    }
}
