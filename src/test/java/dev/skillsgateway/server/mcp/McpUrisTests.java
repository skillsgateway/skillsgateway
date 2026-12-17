package dev.skillsgateway.server.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Properties of the strict {@code skill://} parser (GW_FACADE_0037 — Skills over MCP serving surface),
 * over generated URIs biased toward the characters that spell escapes.
 */
class McpUrisTests {

    private static final String ALPHABET = "ab/.%\\?#:2eEfF5cC ~-_é\u0000";

    private static String randomUri(Random random) {
        StringBuilder uri = new StringBuilder(random.nextInt(10) == 0 ? "file://" : McpUris.SCHEME);
        int length = random.nextInt(24);
        for (int i = 0; i < length; i++) {
            uri.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return uri.toString();
    }

    @Test
    void an_accepted_uri_has_only_plain_segments_and_is_exactly_its_segments_rejoined() {
        Random random = new Random(1061);
        int accepted = 0;
        for (int i = 0; i < 200_000; i++) {
            String uri = randomUri(random);
            Optional<List<String>> segments = McpUris.segments(uri);
            if (segments.isEmpty()) {
                continue;
            }
            accepted++;
            assertThat(McpUris.SCHEME + String.join("/", segments.get())).isEqualTo(uri);
            for (String segment : segments.get()) {
                assertThat(segment)
                        .as("a segment of %s", uri)
                        .isNotEmpty()
                        .isNotEqualTo(".")
                        .isNotEqualTo("..")
                        .doesNotContain("%", "\\", "?", "#", "/", " ");
                assertThat(segment.chars()).allMatch(c -> c > 0x20 && c < 0x7f);
            }
        }
        assertThat(accepted).as("the generator reaches the accepting branch").isGreaterThan(1_000);
    }

    @Test
    void every_dot_segment_spelling_is_refused() {
        for (String uri : List.of(
                "skill://a/../b",
                "skill://a/./b",
                "skill://./a",
                "skill://../a",
                "skill://a/..",
                "skill://a//b",
                "skill://a/b/",
                "skill:///a",
                "skill://",
                "skill://a/%2e%2e/b",
                "skill://a/..%2fb",
                "skill://a\\..\\b",
                "skill://a/b?x",
                "skill://a/b#x",
                "Skill://a/b",
                "file:///a/b")) {
            assertThat(McpUris.segments(uri)).as(uri).isEmpty();
        }
        assertThat(McpUris.segments(null)).isEmpty();
        assertThat(McpUris.segments("skill://hello/hello/SKILL.md")).contains(List.of("hello", "hello", "SKILL.md"));
    }
}
