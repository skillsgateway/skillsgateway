package dev.skillsgateway.server.mcp;

import io.github.reqstool.annotations.Requirements;
import java.util.List;
import java.util.Optional;

/**
 * Strict parsing of {@code skill://} URIs (GW_FACADE_0037). Nothing is decoded or normalised: a URI that
 * is not already in the one form the surface writes is refused, so no spelling of a path can reach a
 * file the index did not list.
 */
final class McpUris {

    static final String SCHEME = "skill://";

    private McpUris() {}

    /**
     * The path segments of a {@code skill://} URI, or empty for anything else: another scheme, a
     * percent-encoding, a backslash, a query or fragment, a character outside printable ASCII, an empty
     * segment, or a {@code .} or {@code ..} segment.
     */
    @Requirements({"GW_FACADE_0037"})
    static Optional<List<String>> segments(String uri) {
        if (uri == null || !uri.startsWith(SCHEME)) {
            return Optional.empty();
        }
        String path = uri.substring(SCHEME.length());
        if (path.isEmpty()) {
            return Optional.empty();
        }
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c <= 0x20 || c >= 0x7f || c == '%' || c == '\\' || c == '?' || c == '#') {
                return Optional.empty();
            }
        }
        List<String> segments = List.of(path.split("/", -1));
        for (String segment : segments) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                return Optional.empty();
            }
        }
        return Optional.of(segments);
    }

    /**
     * Whether a file at {@code relative} within a skill can be named by a URI this surface reads. The
     * index lists only files that pass, so every URI it lists can also be read.
     */
    static boolean isServable(String relative) {
        return segments(SCHEME + relative).isPresent();
    }
}
