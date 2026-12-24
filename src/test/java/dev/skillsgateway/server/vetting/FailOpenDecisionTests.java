package dev.skillsgateway.server.vetting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.skillsgateway.server.approval.NameNormalizer;
import dev.skillsgateway.server.policy.SkillFrontmatter;
import io.github.reqstool.annotations.SVCs;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Where a doubt about content used to clear a decision (GW_VETTING_0083). */
@SVCs({"SVC_GW_VETTING_0083"})
class FailOpenDecisionTests {

    private static final Finding LOW = new Finding("x", Severity.LOW, "SKILL.md", "m");

    @Test
    void a_recorded_fail_or_pending_that_nothing_waived_keeps_objecting() {
        for (VerdictState state : List.of(VerdictState.FAIL, VerdictState.PENDING)) {
            Verdict verdict = new Verdict(state, List.of(LOW), null, "s");
            assertThat(WaiverEvaluation.stillObjects(verdict, List.of(), "sha", Instant.now()))
                    .as(state.name())
                    .isTrue();
        }
    }

    @Test
    void characters_that_render_as_nothing_are_findings_and_do_not_distinguish_names() {
        for (String hidden : List.of("\u034f", "\u3164", "\ufe01", "\udb40\udd00")) {
            Verdict verdict = new PromptInjectionVetter()
                    .vet(new InMemorySnapshot(
                            Map.of("SKILL.md", ("a" + hidden + "b").getBytes(StandardCharsets.UTF_8))));
            assertThat(verdict.findings()).as("U+%04X", hidden.codePointAt(0)).isNotEmpty();
            assertThat(NameNormalizer.collide("claude" + hidden, "claude")).isTrue();
        }
        Verdict emoji = new PromptInjectionVetter()
                .vet(new InMemorySnapshot(
                        Map.of("SKILL.md", "\u2139\ufe0f 1\ufe0f\u20e3 ok".getBytes(StandardCharsets.UTF_8))));
        assertThat(emoji.findings()).isEmpty();
    }

    @Test
    void a_delimiter_with_trailing_space_still_opens_frontmatter() {
        assertThat(SkillFrontmatter.tools("--- \nallowed-tools: Bash\n---\n")).containsExactly("Bash");
    }

    @Test
    void unread_instruction_files_are_named_apart_from_other_unread_files() {
        assertThat(ContentRules.notScanned(List.of("a.png"), "binary"))
                .extracting(Finding::id)
                .containsExactly("file-not-scanned");
        assertThat(ContentRules.notScanned(List.of("a.md"), "binary"))
                .extracting(Finding::id)
                .containsExactly("file-not-scanned", "instructions-not-scanned");
    }

    @Test
    void a_credential_with_a_control_character_is_refused_without_being_quoted() {
        assertThatThrownBy(() -> new ExternalConnectorProperties(
                        "ext",
                        URI.create("https://v.example"),
                        null,
                        null,
                        null,
                        "sec\nret",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining("sec");
    }
}
