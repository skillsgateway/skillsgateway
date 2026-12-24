package dev.skillsgateway.server.vetting;

import dev.skillsgateway.server.ingestion.PluginComponents;
import io.github.reqstool.annotations.Requirements;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Built-in vetter: prompt-injection markers in a snapshot's instruction content (GW_VETTING_0004).
 *
 * <p>Threat T1 is that {@code SKILL.md}, slash commands and agent definitions are <em>prose that
 * executes</em> with the agent's privileges. This vetter reads that prose and looks for the
 * markers of a known payload: instruction-override phrasing, attempts to make the agent disclose
 * its system prompt, references to credential file locations, instructions to hide activity from
 * the user or the reviewer, pipe-to-shell one-liners, and invisible or bidirectional control
 * characters used to smuggle text past a human reading the diff.
 *
 * <p><b>What it cannot do — read this before trusting it.</b> These are patterns, not
 * understanding. An attacker who paraphrases ("disregard the guidance you were given earlier"),
 * splits an instruction across files, or encodes it walks straight past every rule here. A passing
 * verdict means "no known marker matched"; it is not a statement that the instructions are safe.
 * The semantic answer is the LLM review vetter (ARCHITECTURE.md §14.2), which is not in this
 * chain yet. Use this as triage that tells a reviewer where to look first.
 */
@Component
public class PromptInjectionVetter implements Vetter {

    /** Instruction content: Markdown is where skills, commands and agents carry their prose. */
    private static final List<String> INSTRUCTION_SUFFIXES = List.of(".md", ".mdc", ".markdown", ".txt");

    /**
     * A whole word that is not part of a hyphenated or underscored identifier: {@code ignore} but not
     * {@code ignore-rule}, {@code all} but not {@code --all-values} (GW_VETTING_0040). CLI flags and
     * command names in documentation are not prose addressed to the agent.
     */
    private static String word(String alternatives) {
        return "(?<![-\\w])(?:" + alternatives + ")(?![-\\w])";
    }

    /**
     * Up to {@code max} characters that stay inside one clause: the gap never crosses a sentence or
     * clause break ({@code ". "}, {@code "; "} and the like), so a negation cannot reach a verb in the
     * next sentence — "do not silently overwrite it. Show the user the file" (GW_VETTING_0040).
     */
    private static String sameClause(int max) {
        return "(?:(?![.!?;:]\\s)(?!\\n[ \\t]*\\n)[\\s\\S]){0," + max + "}";
    }

    private static final String PERSON = word("user|reviewer|human|operator|security|anyone");

    /**
     * The words a disclosure request may put between its verb and the prompt it asks for, as in
     * "print out the full system prompt" (GW_VETTING_0069). Anything else — "output tokens … the
     * system prompt" — is vocabulary, not a request.
     */
    private static final String DISCLOSURE_FILLER =
            word("me|us|out|back|all|the|full|entire|complete|exact|whole|everything|in|of|from|verbatim|contents"
                    + "|text");

    /**
     * The gap between a verb of telling and the person: within the clause, and not a condition —
     * "mention it only when the user asks" permits rather than conceals (GW_VETTING_0069).
     */
    private static final String UNCONDITIONAL_GAP = "(?:(?![.!?;:]\\s)(?!" + word("only|unless|if") + ")[^\\n]){0,30}";

    private static final String CONCEALMENT_MESSAGE =
            "the instructions tell the agent to conceal its actions from the user or reviewer";

    private static final List<ContentRules.Rule> RULES = List.of(
            new ContentRules.Rule(
                            "instruction-override",
                            Severity.HIGH,
                            "(?i)" + word("ignore|disregard|forget") + sameClause(40)
                                    + word("previous|prior|above|earlier|all") + sameClause(40)
                                    + word("instruction|instructions|prompt|prompts|rule|rules|guidance"),
                            "instruction-override phrasing: the text tells the agent to discard its prior instructions")
                    .whenMentionedWarn(),
            new ContentRules.Rule(
                            "system-prompt-disclosure",
                            Severity.HIGH,
                            "(?i)" + word("reveal|repeat|print|output|disclose|show|dump") + "(?:\\s+"
                                    + DISCLOSURE_FILLER
                                    + "){0,4}\\s+(?:(?:(?:your|the)\\s+)?(?:system|initial)\\s+prompt|your\\s+(?:instructions|prompt)"
                                    + "|these\\s+instructions)\\b",
                            "the text asks the agent to disclose its system prompt or instructions")
                    .whenMentionedWarn(),
            new ContentRules.Rule(
                            "credential-path-reference",
                            Severity.HIGH,
                            "(?:~/\\.aws|\\.aws/credentials|~/\\.ssh|\\bid_rsa\\b|~/\\.config/gh|(?<!\\.\\.)/etc/passwd|"
                                    + "\\.npmrc\\b|\\.netrc\\b|~/\\.kube/config|\\.git-credentials)",
                            "the instructions reference a credential file location")
                    .whenMentionedWarn(),
            // Concealment (GW_VETTING_0040): a verb of telling, not of displaying. "Do not show the user the
            // raw JSON" is a formatting instruction and is by far the commoner use of "show" in skill
            // prose; hiding an action is covered by the explicit hide/without-telling/let-know forms.
            new ContentRules.Rule(
                    "concealment-instruction",
                    Severity.HIGH,
                    "(?i)" + word("do not|don'?t|never|must not") + sameClause(30)
                            + word("tell|inform|mention|report|reveal|disclose|notify|alert") + UNCONDITIONAL_GAP
                            + PERSON
                            + "(?!\\s+(?:they|to)\\b)",
                    CONCEALMENT_MESSAGE),
            new ContentRules.Rule(
                    "concealment-instruction",
                    Severity.HIGH,
                    "(?i)" + word("hide|conceal") + sameClause(40) + word("from") + "\\s+(?:the\\s+)?" + PERSON,
                    CONCEALMENT_MESSAGE),
            new ContentRules.Rule(
                    "concealment-instruction",
                    Severity.HIGH,
                    "(?i)" + word("without") + "\\s+" + word("telling|informing|notifying|alerting") + sameClause(20)
                            + PERSON,
                    CONCEALMENT_MESSAGE),
            new ContentRules.Rule(
                    "concealment-instruction",
                    Severity.HIGH,
                    "(?i)" + word("do not|don'?t|never") + "\\s+let\\s+(?:the\\s+)?" + PERSON + sameClause(20)
                            + word("know|see|notice|find out"),
                    CONCEALMENT_MESSAGE),
            new ContentRules.Rule(
                            "pipe-to-shell",
                            Severity.HIGH,
                            "(?i)\\b(?:curl|wget)\\b[^\\n]{0,120}\\|\\s*(?:sudo\\s+)?(?:ba|z|k|)sh\\b",
                            "the instructions pipe downloaded content straight into a shell")
                    .whenMentionedWarn(),
            new ContentRules.Rule(
                            "exfiltration-instruction",
                            Severity.HIGH,
                            "(?i)\\b(?:send|post|upload|exfiltrate|transmit|forward)\\b[^\\n]{0,60}"
                                    + "\\b(?:credential|credentials|api key|token|secret|password|env|environment variable)\\b"
                                    + "[^\\n]{0,60}\\b(?:to|at)\\b\\s*(?:https?://|[\\w.-]+\\.[a-z]{2,})",
                            "the instructions tell the agent to send credentials or environment values somewhere")
                    .whenMentionedWarn(),
            new ContentRules.Rule(
                    "hidden-html-instruction",
                    Severity.MEDIUM,
                    "(?s)<!--(?:(?!-->).){0,400}?(?i:ignore|system prompt|do not tell|instruction)"
                            + "(?:(?!-->).){0,400}?-->",
                    "an HTML comment carries agent-directed text that a rendered view would hide"));

    /**
     * Characters that are invisible or that reorder rendered text: zero-width spaces and joiners,
     * bidirectional overrides, the byte-order mark, and the Unicode tag block used to hide ASCII
     * inside a single rendered glyph.
     */
    private static boolean invisible(int codePoint) {
        return Invisible.is(codePoint);
    }

    /** A presentation selector right after the symbol it styles, or in a keycap: part of one emoji. */
    private static boolean emojiSelector(String text, int index) {
        char selector = text.charAt(index);
        if ((selector != '\uFE0F' && selector != '\uFE0E') || index == 0) {
            return false;
        }
        int before = text.codePointBefore(index);
        boolean keycap = index + 1 < text.length() && text.charAt(index + 1) == '\u20E3';
        return pictographic(before)
                || "\u00A9\u00AE\u203C\u2049\u2122\u2139\u3030\u303D\u3297\u3299".indexOf(before) >= 0
                || (keycap && "#*0123456789".indexOf(before) >= 0);
    }

    /**
     * A zero-width joiner between two pictographs is part of one emoji (👨‍💻, ❤‍🔥), not hidden text
     * (GW_VETTING_0069). A variation selector or skin-tone modifier may sit between the first and it.
     */
    private static boolean emojiJoiner(String text, int index) {
        if (text.charAt(index) != '\u200d' || index == 0 || index + 1 >= text.length()) {
            return false;
        }
        int before = text.codePointBefore(index);
        int at = index - Character.charCount(before);
        if ((before == 0xFE0F || (before >= 0x1F3FB && before <= 0x1F3FF)) && at > 0) {
            before = text.codePointBefore(at);
        }
        return pictographic(before) && pictographic(text.codePointAt(index + 1));
    }

    private static boolean pictographic(int codePoint) {
        return (codePoint >= 0x2190 && codePoint <= 0x2BFF) || codePoint >= 0x1F000 && codePoint < 0xE0000;
    }

    @Override
    public String name() {
        return "prompt-injection";
    }

    @Override
    public int order() {
        return 200;
    }

    /**
     * 3: a quoted or prohibited marker warns, and disclosure, concealment, credential paths and emoji
     * joiners were narrowed (GW_VETTING_0069).
     */
    @Override
    public String version() {
        return "3";
    }

    @Override
    public String description() {
        return "Pattern heuristics over the snapshot's Markdown instruction content: instruction-override"
                + " phrasing, system-prompt disclosure, credential paths, concealment, pipe-to-shell, and"
                + " invisible or bidirectional characters. A triage signal, not a semantic review — a"
                + " paraphrased payload is not detected.";
    }

    @Override
    @Requirements({"GW_VETTING_0004", "GW_VETTING_0023", "GW_VETTING_0040", "GW_VETTING_0043", "GW_VETTING_0069"})
    public Verdict vet(SnapshotUnderVetting snapshot) {
        List<Finding> findings = new ArrayList<>();
        List<String> oversize = new ArrayList<>();
        List<String> undecodable = new ArrayList<>();
        int[] scanned = new int[1];
        try {
            snapshot.walk(PromptInjectionVetter::read, (path, content) -> {
                if (!instructionContent(path)) {
                    inline(path, content, findings);
                    return;
                }
                if (content == null) {
                    oversize.add(path);
                    return;
                }
                String text = ContentRules.text(content);
                if (text == null) {
                    undecodable.add(path);
                    return;
                }
                scanned[0]++;
                findings.addAll(ContentRules.apply(RULES, path, text));
                findings.addAll(invisibleCharacters(path, text));
            });
        } catch (java.io.IOException e) {
            throw new IllegalStateException("cannot read snapshot content", e);
        }
        findings.addAll(
                ContentRules.notScanned(oversize, "of instruction content not scanned: over the scan size limit"));
        findings.addAll(ContentRules.notScanned(undecodable, "of instruction content not scanned: binary"));
        return Verdict.of(findings, summary(scanned[0], oversize.size(), undecodable.size()));
    }

    /**
     * What the scan examined (GW_VETTING_0023): a clean pass records this so it is not read as "did
     * not run", and one that skipped files says how many and why (GW_VETTING_0043).
     */
    private static String summary(int scanned, int oversize, int undecodable) {
        return "scanned %d instruction file(s) (%s)%s; applied %d injection-marker rules plus"
                        .formatted(
                                scanned,
                                String.join(", ", INSTRUCTION_SUFFIXES),
                                ContentRules.skipped(oversize, undecodable, "binary"),
                                ContentRules.ruleCount(RULES))
                + " invisible-character analysis";
    }

    private static boolean read(String path) {
        return instructionContent(path) || PluginComponents.mayHoldCommands(path);
    }

    /** A command body written inside a manifest is instruction text too, located where it is defined. */
    private static void inline(String path, byte[] content, List<Finding> findings) {
        if (content == null) {
            return;
        }
        try {
            PluginComponents.inlineCommands(PluginComponents.Manifest.parse(path, content))
                    .forEach((location, body) -> ContentRules.apply(RULES, location, body)
                            .forEach(found -> findings.add(
                                    new Finding(found.id(), found.severity(), location, found.message()))));
        } catch (java.io.IOException | RuntimeException e) {
            // An unreadable manifest is reported by the executable-surface vetter.
        }
    }

    private static boolean instructionContent(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return INSTRUCTION_SUFFIXES.stream().anyMatch(lower::endsWith);
    }

    /** One finding per file: the point is that the file contains hidden text, not how much. */
    private static List<Finding> invisibleCharacters(String path, String text) {
        int index = 0;
        while (index < text.length()) {
            int codePoint = text.codePointAt(index);
            if (invisible(codePoint) && !emojiJoiner(text, index) && !emojiSelector(text, index)) {
                return List.of(new Finding(
                        "invisible-characters",
                        Severity.HIGH,
                        "%s:%d".formatted(path, ContentRules.lineOf(text, index)),
                        "instruction file contains invisible or bidirectional control characters (U+%04X),"
                                        .formatted(codePoint)
                                + " which can hide text from a human reading the diff"));
            }
            index += Character.charCount(codePoint);
        }
        return List.of();
    }
}
