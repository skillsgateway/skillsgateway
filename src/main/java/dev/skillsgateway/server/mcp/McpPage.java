package dev.skillsgateway.server.mcp;

import java.util.List;

/** One page of a sorted listing, and the cursor of the next page ({@code null} on the last). */
record McpPage<T>(List<T> items, String nextCursor) {

    /** The page of {@code all} that starts at the offset {@code cursor} names, at most {@code size} long. */
    static <T> McpPage<T> of(List<T> all, McpCursor.Offset cursor, int size) {
        int offset = cursor.value();
        if (offset >= all.size()) {
            return new McpPage<>(List.of(), null);
        }
        int end = Math.min(all.size(), offset + size);
        return new McpPage<>(List.copyOf(all.subList(offset, end)), end < all.size() ? McpCursor.encode(end) : null);
    }
}
