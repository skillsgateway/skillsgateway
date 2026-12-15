package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A stateless MCP client for revision {@code 2026-07-28}, speaking plain HTTP to the running test
 * server: the MCP surface is a servlet of its own, which MockMvc does not reach. Every request
 * carries the same JSON-RPC id, so two answers can be compared byte for byte.
 */
final class McpTestClient {

    static final String PROTOCOL = "2026-07-28";

    static final JsonMapper JSON = JsonMapper.builder().build();

    private final String base;

    McpTestClient(int port) {
        this.base = "http://127.0.0.1:" + port;
    }

    String base() {
        return base;
    }

    /** One HTTP answer: status, headers and body as received. */
    record Answer(int status, Map<String, List<String>> headers, String body) {

        JsonNode json() {
            return JSON.readTree(body);
        }

        /** The JSON-RPC result, failing the test when the answer is anything else. */
        JsonNode result() {
            assertThat(status).as("HTTP status of %s", body).isEqualTo(200);
            JsonNode json = json();
            assertThat(json.has("error")).as("a result, not an error: %s", body).isFalse();
            return json.get("result");
        }

        JsonNode error() {
            JsonNode json = json();
            assertThat(json.has("error")).as("an error: %s", body).isTrue();
            return json.get("error");
        }

        String header(String name) {
            return headers.entrySet().stream()
                    .filter(entry -> entry.getKey().equalsIgnoreCase(name))
                    .flatMap(entry -> entry.getValue().stream())
                    .findFirst()
                    .orElse(null);
        }
    }

    /** A JSON-RPC request with the request metadata the revision requires, and the headers it mirrors. */
    Answer call(String path, String authorization, String method, Map<String, Object> params) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (authorization != null) {
            headers.put("Authorization", authorization);
        }
        return call(path, headers, method, params);
    }

    Answer call(String path, Map<String, String> extraHeaders, String method, Map<String, Object> params) {
        Map<String, Object> withMeta = new LinkedHashMap<>(params);
        withMeta.put(
                "_meta",
                Map.of(
                        "io.modelcontextprotocol/protocolVersion", PROTOCOL,
                        "io.modelcontextprotocol/clientInfo", Map.of("name", "sgw-test", "version", "1"),
                        "io.modelcontextprotocol/clientCapabilities", Map.of()));
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("jsonrpc", "2.0");
        request.put("id", 1);
        request.put("method", method);
        request.put("params", withMeta);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Mcp-Method", method);
        headers.put("MCP-Protocol-Version", PROTOCOL);
        if ("resources/read".equals(method) && params.get("uri") instanceof String uri) {
            headers.put(
                    "Mcp-Name",
                    "=?base64?" + Base64.getEncoder().encodeToString(uri.getBytes(StandardCharsets.UTF_8)) + "?=");
        }
        headers.putAll(extraHeaders);
        return post(path, headers, JSON.writeValueAsString(request));
    }

    Answer post(String path, Map<String, String> headers, String body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        headers.forEach(request::setHeader);
        return send(request.build());
    }

    Answer get(String path, Map<String, String> headers) {
        HttpRequest.Builder request =
                HttpRequest.newBuilder(URI.create(base + path)).GET();
        headers.forEach(request::header);
        return send(request.build());
    }

    private static Answer send(HttpRequest request) {
        try (HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .build()) {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            return new Answer(response.statusCode(), response.headers().map(), response.body());
        } catch (Exception e) {
            throw new IllegalStateException("request to " + request.uri() + " failed", e);
        }
    }

    // Conveniences over the Skills extension's methods.

    static String bearer(String token) {
        return "Bearer " + token;
    }

    Answer discover(String path, String authorization) {
        return call(path, authorization, "server/discover", Map.of());
    }

    Answer list(String path, String authorization, String cursor) {
        return call(path, authorization, "skills/list", cursor == null ? Map.of() : Map.of("cursor", cursor));
    }

    /** Every skill entry, following {@code nextCursor} to the end. */
    List<JsonNode> listAll(String path, String authorization) {
        List<JsonNode> skills = new ArrayList<>();
        String cursor = null;
        for (int page = 0; page < 10_000; page++) {
            JsonNode result = list(path, authorization, cursor).result();
            result.get("skills").values().forEach(skills::add);
            JsonNode next = result.get("nextCursor");
            if (next == null || next.isNull()) {
                return skills;
            }
            cursor = next.asString();
        }
        throw new AssertionError("skills/list never ended");
    }

    List<String> listedUris(String path, String authorization) {
        return listAll(path, authorization).stream()
                .map(skill -> skill.get("uri").asString())
                .toList();
    }

    Answer get(String path, String authorization, String uri) {
        return call(path, authorization, "skills/get", Map.of("uri", uri));
    }

    Answer read(String path, String authorization, String uri) {
        return call(path, authorization, "resources/read", Map.of("uri", uri));
    }

    Answer directory(String path, String authorization, String uri) {
        return call(path, authorization, "resources/directory/read", Map.of("uri", uri));
    }

    /** The bytes a successful {@code resources/read} returned, whether as text or as a base64 blob. */
    static byte[] bytesOf(JsonNode readResult) {
        JsonNode contents = readResult.get("contents");
        assertThat(contents.size()).as("one content item: %s", readResult).isEqualTo(1);
        JsonNode item = contents.get(0);
        if (item.has("text")) {
            return item.get("text").asString().getBytes(StandardCharsets.UTF_8);
        }
        return Base64.getDecoder().decode(item.get("blob").asString());
    }
}
