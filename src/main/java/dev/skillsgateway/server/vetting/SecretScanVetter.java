package dev.skillsgateway.server.vetting;

import io.github.reqstool.annotations.Requirements;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Built-in vetter: credential material committed into a snapshot (GW_VETTING_0003).
 *
 * <p>Credentials in a skill repository are exfiltrated to every developer who installs it, and they
 * are the most mechanically detectable class of harmful content — shaped tokens (AWS, GitHub,
 * Slack, Google), PEM private-key blocks, and assignment-shaped high-entropy values.
 *
 * <p><b>What it cannot do.</b> It matches shapes. A credential with no distinctive shape, one split
 * across lines, one base64-wrapped, or one that simply looks like prose walks past it. A pass here
 * means "none of these patterns matched", never "there are no secrets".
 *
 * <p>Findings never echo the matched value — the ledger and the portal would then hold the secret
 * the vetter was complaining about.
 */
@Component
public class SecretScanVetter implements Vetter {

    /** Assignment-shaped candidates: the value is entropy-tested rather than shape-tested. */
    private static final Pattern ASSIGNED_SECRET = Pattern.compile(
            // Names such as DB_PASSWORD or client_secret_value hold a secret too.
            "(?i)(?<![\\w-])[\\w-]{0,40}?(api[_-]?key|secret|token|password|passwd|credential|private[_-]?key)"
                    + "[\\w-]{0,40}"
                    + "\\s*[:=]\\s*[\"']?([A-Za-z0-9+/=_\\-]{24,})[\"']?");

    /** Above this, an assignment-shaped value is random enough to be a real credential. */
    private static final double ENTROPY_THRESHOLD = 4.0;

    private static final int MAX_REDACTED = 16 * 1024;

    /** What {@link #redact} puts in place of a value the rules below would report. */
    static final String REDACTED = "[redacted]";

    /** A private key from its header to its footer, or to the end of a text that lacks one. */
    private static final Pattern PRIVATE_KEY =
            Pattern.compile("-----BEGIN (?:RSA |DSA |EC |OPENSSH |PGP |ENCRYPTED )?PRIVATE KEY(?: BLOCK)?-----"
                    + "(?:(?!-----END)[\\s\\S])*+(?:-----END [A-Z ]*PRIVATE KEY(?: BLOCK)?-----)?");

    private static final List<ContentRules.Rule> RULES = List.of(
            new ContentRules.Rule(
                    "aws-access-key-id",
                    Severity.CRITICAL,
                    "\\b(?:AKIA|ASIA|AGPA|AIDA|AROA|AIPA|ANPA|ANVA|ABIA|ACCA)[0-9A-Z]{16}\\b",
                    "an AWS access key id is committed in this file"),
            new ContentRules.Rule(
                    "aws-secret-access-key",
                    Severity.CRITICAL,
                    "(?i)aws[^\\n]{0,24}?(?:secret|private)[^\\n]{0,24}?[\"'][A-Za-z0-9/+=]{40}[\"']",
                    "an AWS secret access key is committed in this file"),
            new ContentRules.Rule(
                    "private-key-block",
                    Severity.CRITICAL,
                    "-----BEGIN (?:RSA |DSA |EC |OPENSSH |PGP |ENCRYPTED )?PRIVATE KEY(?: BLOCK)?-----",
                    "a private key block is committed in this file"),
            new ContentRules.Rule(
                    "github-token",
                    Severity.CRITICAL,
                    "\\b(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{36}\\b",
                    "a GitHub access token is committed in this file"),
            new ContentRules.Rule(
                    "slack-token",
                    Severity.HIGH,
                    "\\bxox[abposr]-[A-Za-z0-9-]{10,}\\b",
                    "a Slack token is committed in this file"),
            new ContentRules.Rule(
                    "google-api-key",
                    Severity.HIGH,
                    "\\bAIza[0-9A-Za-z_\\-]{35}\\b",
                    "a Google API key is committed in this file"),
            new ContentRules.Rule(
                    "json-web-token",
                    Severity.MEDIUM,
                    "\\beyJ[A-Za-z0-9_-]{8,}\\.eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\b",
                    "a JSON Web Token is committed in this file"));

    @Override
    public String name() {
        return "secret-scan";
    }

    @Override
    public int order() {
        return 100;
    }

    @Override
    public String description() {
        return "Regex and entropy rules over the snapshot's text files: cloud access keys, private key"
                + " blocks, forge and messaging tokens, and assignment-shaped high-entropy values."
                + " Shape-based, so an unshaped or obfuscated credential is not detected.";
    }

    @Override
    @Requirements({"GW_VETTING_0003", "GW_VETTING_0023", "GW_VETTING_0043"})
    public Verdict vet(SnapshotUnderVetting snapshot) {
        List<Finding> findings = new ArrayList<>();
        List<String> oversize = new ArrayList<>();
        List<String> binary = new ArrayList<>();
        int[] scanned = new int[1];
        try {
            // No path selection: a credential is as likely in a script or a config file as in
            // prose, so this vetter is the one that genuinely wants the whole tree.
            snapshot.walk((path, content) -> {
                if (content == null) {
                    oversize.add(path);
                    return;
                }
                String text = ContentRules.text(content);
                if (text == null) {
                    // Binary: reported, not silently dropped, so a reviewer knows the coverage gap.
                    binary.add(path);
                    return;
                }
                scanned[0]++;
                findings.addAll(ContentRules.apply(RULES, path, text));
                findings.addAll(highEntropyAssignments(path, text));
            });
        } catch (java.io.IOException e) {
            // Reading the snapshot failed midway; the chain records this as an error, which blocks.
            throw new IllegalStateException("cannot read snapshot content", e);
        }
        findings.addAll(ContentRules.notScanned(oversize, "not scanned: over the scan size limit"));
        findings.addAll(ContentRules.notScanned(binary, "not scanned: binary, so text rules do not apply"));
        return Verdict.of(findings, summary(scanned[0], oversize.size(), binary.size()));
    }

    /**
     * What the scan examined (GW_VETTING_0023): a clean pass records this so it is not read as "did
     * not run", and one that skipped files says how many and why (GW_VETTING_0043).
     */
    private static String summary(int scanned, int oversize, int binary) {
        return "scanned %d text file(s)%s; applied %d secret-shape rules plus high-entropy assignment analysis"
                .formatted(scanned, ContentRules.skipped(oversize, binary, "binary"), RULES.size());
    }

    /**
     * {@code text} with every value these rules would report replaced by {@value #REDACTED}
     * (GW_VETTING_0065), for held upstream text shown to readers the approver gate does not cover.
     */
    @Requirements({"GW_VETTING_0065"})
    public static String redact(String text) {
        if (text == null) {
            return null;
        }
        // Bounded first: what is cut is not shown, and the rules below backtrack (GW_VETTING_0083).
        if (text.length() > MAX_REDACTED) {
            text = text.substring(0, MAX_REDACTED) + "…";
        }
        String redacted = PRIVATE_KEY.matcher(InterruptibleText.of(text)).replaceAll(REDACTED);
        for (ContentRules.Rule rule : RULES) {
            redacted = rule.pattern().matcher(InterruptibleText.of(redacted)).replaceAll(REDACTED);
        }
        Matcher matcher = ASSIGNED_SECRET.matcher(InterruptibleText.of(redacted));
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String kept = ContentRules.entropy(matcher.group(2)) >= ENTROPY_THRESHOLD
                    ? redacted.substring(matcher.start(), matcher.start(2))
                            + REDACTED
                            + redacted.substring(matcher.end(2), matcher.end())
                    : matcher.group();
            matcher.appendReplacement(out, Matcher.quoteReplacement(kept));
        }
        return matcher.appendTail(out).toString();
    }

    /** Assignment-shaped values that are random enough to be credentials rather than identifiers. */
    private static List<Finding> highEntropyAssignments(String path, String text) {
        List<Finding> findings = new ArrayList<>();
        Matcher matcher = ASSIGNED_SECRET.matcher(InterruptibleText.of(text));
        LineIndex lines = LineIndex.of(text);
        while (matcher.find()) {
            String value = matcher.group(2);
            if (ContentRules.entropy(value) >= ENTROPY_THRESHOLD) {
                findings.add(new Finding(
                        "high-entropy-assignment",
                        Severity.HIGH,
                        "%s:%d".formatted(path, lines.lineOf(matcher.start())),
                        "a high-entropy value is assigned to '%s' in this file".formatted(matcher.group(1))));
            }
        }
        return findings;
    }
}
