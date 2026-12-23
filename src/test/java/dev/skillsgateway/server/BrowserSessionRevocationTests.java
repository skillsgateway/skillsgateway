package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.reqstool.annotations.SVCs;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * What ends a browser session before its holder does: an administrator revoking the principal
 * (GW_AUTH_0095) and the absolute lifetime (GW_AUTH_0096). Real sessions from a real sign-in,
 * because {@code oidcLogin()} never touches the session store.
 */
class BrowserSessionRevocationTests extends AbstractIdentityProviderTest {

    private static final String PRINCIPALS = "/api/v1/tokens/principals/{principal}";

    @Autowired
    private JdbcClient jdbc;

    @Test
    @SVCs({"SVC_GW_AUTH_0121"})
    void revoking_a_principal_ends_every_browser_session_of_theirs() throws Exception {
        Map<String, String> first = signIn();
        Map<String, String> second = signIn();
        assertThat(me(first)).isEqualTo(200);
        assertThat(me(second)).isEqualTo(200);

        revoke("somebody-else");
        assertThat(me(first)).as("another principal's revocation").isEqualTo(200);

        revoke("user");

        assertThat(me(first)).isEqualTo(401);
        assertThat(me(second)).isEqualTo(401);
    }

    @Test
    @SVCs({"SVC_GW_AUTH_0122"})
    void a_session_older_than_the_absolute_lifetime_is_no_session_however_active() throws Exception {
        Map<String, String> jar = signIn();

        age(Duration.ofHours(11));
        assertThat(me(jar)).as("inside the default lifetime").isEqualTo(200);

        age(Duration.ofHours(13));
        assertThat(me(jar)).as("past the default lifetime").isEqualTo(401);
    }

    private void revoke(String principal) throws Exception {
        mockMvc.perform(delete(PRINCIPALS, principal).with(oidcLogin().idToken(token -> token.subject("root"))))
                .andExpect(status().isOk());
    }

    /** Backdates every session of the signed-in principal; last access stays where it is. */
    private void age(Duration age) {
        jdbc.sql("UPDATE spring_session SET creation_time = :created WHERE principal_name = 'user'")
                .param("created", System.currentTimeMillis() - age.toMillis())
                .update();
    }

    private Map<String, String> signIn() throws Exception {
        Map<String, String> jar = new LinkedHashMap<>();
        HttpResponse<String> started = get("/oauth2/authorization/idp", jar);
        String location = started.headers().firstValue("location").orElseThrow();
        Map<String, String> query = Arrays.stream(
                        URI.create(location).getRawQuery().split("&"))
                .map(pair -> pair.split("=", 2))
                .collect(Collectors.toMap(
                        pair -> pair[0], pair -> URLDecoder.decode(pair[1], StandardCharsets.UTF_8), (a, b) -> a));
        // The code is the nonce, which is how the stand-in provider fills the ID token.
        HttpResponse<String> callback = get(
                "/login/oauth2/code/idp?code=" + encode(query.get("nonce")) + "&state=" + encode(query.get("state")),
                jar);
        assertThat(callback.statusCode()).as(callback.body()).isEqualTo(302);
        return jar;
    }

    private int me(Map<String, String> jar) throws Exception {
        return get("/api/v1/me", jar).statusCode();
    }

    private HttpResponse<String> get(String path, Map<String, String> jar) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (!jar.isEmpty()) {
            request.header(
                    "Cookie",
                    jar.entrySet().stream()
                            .map(cookie -> cookie.getKey() + "=" + cookie.getValue())
                            .collect(Collectors.joining("; ")));
        }
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            for (String cookie : response.headers().allValues("set-cookie")) {
                String[] pair = cookie.split(";", 2)[0].split("=", 2);
                if (pair.length == 2 && !pair[1].isEmpty()) {
                    jar.put(pair[0], pair[1]);
                } else {
                    jar.remove(pair[0]);
                }
            }
            return response;
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
