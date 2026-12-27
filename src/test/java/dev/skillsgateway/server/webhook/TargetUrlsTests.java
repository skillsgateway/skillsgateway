package dev.skillsgateway.server.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.reqstool.annotations.SVCs;
import org.junit.jupiter.api.Test;

class TargetUrlsTests {

    @Test
    @SVCs({"SVC_GW_AUDIT_0012"})
    void a_credential_is_refused_and_only_the_host_is_repeated() {
        assertThatThrownBy(() -> TargetUrls.requireNoUserinfo("https://user:pw@sink.example/x"))
                .hasMessageContaining("credential");
        TargetUrls.requireNoUserinfo("https://sink.example/x@y");
        assertThat(TargetUrls.host("https://sink.example/hook?token=secret")).isEqualTo("sink.example");
    }
}
