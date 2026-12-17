package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.reqstool.annotations.SVCs;
import java.time.Duration;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The loads report over MCP reads on the ledger (GW_OBSERVABILITY_0010). */
class LoadsTests extends AbstractNamedAdminsTest {

    private static final JsonMapper MAPPER = new JsonMapper();

    @Autowired
    private JdbcClient jdbc;

    @Test
    @SVCs({"SVC_GW_OBSERVABILITY_0010"})
    void the_loads_report_counts_the_window_states_its_caveats_and_names_no_identity() throws Exception {
        String marketplace = uniqueName("loads");
        String reader = uniqueName("secretreader");
        load(marketplace, "pack/review", reader, 1);
        load(marketplace, "pack/review", reader, 2);
        load(marketplace, "plain", reader, 3);
        load(marketplace, "pack/review", reader, 40);

        JsonNode thirty = report("auditor", "/api/v1/adoption/loads?days=30");
        assertThat(thirty.get("measure").asString()).isEqualTo("loads");
        assertThat(thirty.get("days").asInt()).isEqualTo(30);
        assertThat(thirty.get("statement").asString()).isNotBlank();
        assertThat(thirty.get("caveats")).hasSize(5);
        assertThat(thirty.get("caveats").toString())
                .contains("lower bound")
                .contains("over-count")
                .contains("retrieval, not adherence")
                .contains("git")
                .contains("what the ledger still holds");
        assertThat(count(thirty, marketplace, "pack/review")).isEqualTo(2);
        assertThat(count(thirty, marketplace, "plain")).isEqualTo(1);
        assertThat(count(report("auditor", "/api/v1/adoption/loads?days=365"), marketplace, "pack/review"))
                .isEqualTo(3);
        assertThat(report("auditor", "/api/v1/adoption/loads?days=0")
                        .get("days")
                        .asInt())
                .isEqualTo(1);

        // Each row carries exactly marketplace, skill, loads and lastLoad: no identity, no token, no source.
        assertThat(thirty.toString()).doesNotContain(reader).doesNotContain("principal");
        for (JsonNode skill : thirty.get("skills")) {
            assertThat(skill.propertyNames()).containsExactlyInAnyOrder("marketplace", "skill", "loads", "lastLoad");
        }
    }

    @Test
    @SVCs({"SVC_GW_OBSERVABILITY_0010"})
    void a_viewer_is_refused_the_loads_report() throws Exception {
        mockMvc.perform(get("/api/v1/adoption/loads")
                        .with(oidcLogin().idToken(token -> token.subject(uniqueName("viewer")))))
                .andExpect(status().isForbidden());
    }

    private void load(String marketplace, String skill, String principal, int daysAgo) {
        jdbc.sql("INSERT INTO fetch_log (ts, source, principal, marketplace, event, ref, sha, detail)"
                        + " VALUES (:ts, '127.0.0.1', :principal, :marketplace, 'mcp-load', '/mcp', 'abc',"
                        + " :detail)")
                .param("ts", OffsetDateTime.now().minus(Duration.ofDays(daysAgo)))
                .param("principal", principal)
                .param("marketplace", marketplace)
                .param("detail", "skill=" + skill + " path=SKILL.md")
                .update();
    }

    private JsonNode report(String subject, String uri) throws Exception {
        String body = mockMvc.perform(get(uri).with(oidcLogin().idToken(token -> token.subject(subject))))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return MAPPER.readTree(body);
    }

    private static long count(JsonNode report, String marketplace, String skill) {
        for (JsonNode entry : report.get("skills")) {
            if (marketplace.equals(entry.get("marketplace").asString())
                    && skill.equals(entry.get("skill").asString())) {
                return entry.get("loads").asLong();
            }
        }
        return 0;
    }
}
