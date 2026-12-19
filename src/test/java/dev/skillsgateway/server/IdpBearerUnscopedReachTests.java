package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.skillsgateway.server.facade.HeldContentController;
import dev.skillsgateway.server.persistence.Snapshot;
import io.github.reqstool.annotations.SVCs;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * With no marketplace table, an identity-provider token reads every marketplace, as it did before the
 * table existed (GW_AUTH_0094). In the {@link AbstractIdentityProviderTest} context, which configures
 * none, so this costs no context of its own.
 */
class IdpBearerUnscopedReachTests extends AbstractIdentityProviderTest {

    private static final HttpClient HTTP =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    @Test
    @SVCs({"SVC_GW_AUTH_0119"})
    void with_no_table_an_identity_provider_token_reads_every_marketplace() throws Exception {
        String a = uniqueName("unscopeda");
        String b = uniqueName("unscopedb");
        Snapshot servedA = approve(registerAndIngest(a, createUpstream(DEFAULT_MANIFEST))
                .snapshot()
                .id());
        Snapshot servedB = approve(registerAndIngest(b, createUpstream(DEFAULT_MANIFEST))
                .snapshot()
                .id());
        String token = IdpBearerFixture.validToken("sso-unscoped");

        for (String marketplace : List.of(a, b)) {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(facadeUrl(marketplace, null) + "/info/refs?service=git-upload-pack"))
                    .header("Authorization", "Bearer " + token)
                    .build();
            assertThat(HTTP.send(request, HttpResponse.BodyHandlers.discarding())
                            .statusCode())
                    .as(marketplace)
                    .isEqualTo(200);
        }

        String body = mockMvc.perform(post("/status/v1/snapshots")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"holdings\":[{\"marketplace\":\"" + a + "\",\"sha\":\"" + servedA.sha()
                                + "\"},{\"marketplace\":\"" + b + "\",\"sha\":\"" + servedB.sha() + "\"}]}")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        JsonNode results = new JsonMapper().readTree(body).get("results");
        assertThat(results.get(0).get("state").asString()).isEqualTo(HeldContentController.APPROVED);
        assertThat(results.get(1).get("state").asString()).isEqualTo(HeldContentController.APPROVED);
    }
}
