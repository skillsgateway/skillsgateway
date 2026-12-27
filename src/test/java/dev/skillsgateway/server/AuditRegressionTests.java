package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.skillsgateway.server.auth.TokenService;
import dev.skillsgateway.server.ingestion.SnapshotContentService;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Provisioning, onboarding and size cases from the hardening pass. */
class AuditRegressionTests extends AbstractNamedAdminsTest {

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private SnapshotContentService contentService;

    @Autowired
    private Environment environment;

    @Test
    void an_audit_sink_and_a_subscriber_stop_when_the_credential_that_made_them_is_revoked() throws Exception {
        TokenService.IssuedToken machine = tokenService.createMachineCredential(
                "scope-walk-machine",
                "provisioner",
                List.of("webhooks:write", "audit-sinks:write"),
                Instant.now().plus(30, ChronoUnit.DAYS),
                "root");
        String hook = uniqueName("hook");
        String sink = uniqueName("sink");
        mockMvc.perform(post("/api/v1/webhooks")
                        .header("Authorization", "Bearer " + machine.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"%s\",\"url\":\"https://hooks.invalid/x\",\"events\":[\"*\"]}"
                                .formatted(hook)))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/v1/audit/sinks")
                        .header("Authorization", "Bearer " + machine.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"%s\",\"url\":\"https://siem.invalid/x\",\"after\":%d}"
                                .formatted(sink, fetchLogRepository.maxId())))
                .andExpect(status().isCreated());
        assertThat(enabledSubscribers(hook, sink)).isEqualTo(2);

        mockMvc.perform(delete("/api/v1/tokens/machine/{id}", machine.id())
                        .with(oidcLogin().idToken(token -> token.subject("root"))))
                .andExpect(status().is2xxSuccessful());

        assertThat(enabledSubscribers(hook, sink)).isZero();
    }

    private long enabledSubscribers(String hook, String sink) {
        return jdbc.sql("SELECT count(*) FROM webhook_subscribers w WHERE w.enabled AND (w.name = :hook OR w.id IN"
                        + " (SELECT subscriber_id FROM audit_sinks WHERE name = :sink))")
                .param("hook", hook)
                .param("sink", sink)
                .query(Long.class)
                .single();
    }

    @Test
    void a_url_change_turns_automatic_approval_off() throws Exception {
        String name = uniqueName("moved");
        marketplaceRepository.register(name, "file:///nowhere/" + name + "/a.git", null, "alice");
        jdbc.sql("UPDATE marketplaces SET auto_approval_enabled = TRUE, auto_approval_set_by = 'root',"
                        + " auto_approval_set_at = now(), auto_approval_reason = 'vendor',"
                        + " auto_approval_expires_at = now() + interval '1 day' WHERE name = :name")
                .param("name", name)
                .update();

        mockMvc.perform(put("/api/v1/marketplaces/{name}/url", name)
                        .with(oidcLogin().idToken(token -> token.subject("root")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"%s\"}"
                                .formatted(createUpstream(DEFAULT_MANIFEST).toUri())))
                .andExpect(status().isOk());

        assertThat(jdbc.sql("SELECT auto_approval_enabled FROM marketplaces WHERE name = :name")
                        .param("name", name)
                        .query(Boolean.class)
                        .single())
                .isFalse();
    }

    @Test
    void an_oversized_manifest_is_neither_ingested_nor_read_back() throws Exception {
        String manifest = DEFAULT_MANIFEST + " ".repeat(2 * 1024 * 1024);

        Registered registered = registerAndIngest(uniqueName("bigmanifest"), createUpstream(manifest));

        assertThat(registered.snapshot().violation()).contains("larger than");
        assertThatThrownBy(() -> contentService.content(registered.snapshot().id()))
                .rootCause()
                .hasMessageContaining("larger than");
    }

    @Test
    void each_scheduled_sweep_has_a_thread_of_its_own() {
        assertThat(environment.getProperty("spring.task.scheduling.pool.size", Integer.class, 1))
                .isGreaterThanOrEqualTo(8);
    }
}
