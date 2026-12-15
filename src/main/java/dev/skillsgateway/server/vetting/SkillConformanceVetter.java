package dev.skillsgateway.server.vetting;

import dev.skillsgateway.server.config.SkillsGatewayProperties;
import dev.skillsgateway.server.ingestion.SkillLayout;
import dev.skillsgateway.server.policy.SkillFrontmatter;
import io.github.reqstool.annotations.Requirements;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Built-in vetter: SKILL.md conformance against a pinned Agent Skills specification (GW_INGEST_0028).
 *
 * <p>The rest of the chain asks whether content is dangerous. This asks whether a skill is well
 * formed — whether its frontmatter carries the fields an agent needs to load and select it, in the
 * shapes the specification defines. The answer is the one kind of objection a reviewer can act on
 * without judgement: a named missing field is a fact its publisher can fix, where a heuristic
 * scanner's objection is a probability.
 *
 * <p>The specification is {@link SkillSpec vendored and dated}, never fetched — a chain run must be
 * reproducible from the repository alone — and its pin is recorded as this vetter's
 * {@link #version()}, so a snapshot flagged today that cleared last month is attributable to the
 * specification bump rather than guessed at (GW_VETTING_0012).
 *
 * <p><b>Posture.</b> Advisory by default: every defect is a {@code MEDIUM} finding, which warns
 * and blocks nothing. A verdict covers the whole snapshot, so a blocking default would let one
 * malformed skill hold up every other skill beside it, and a formatting defect is not the kind of
 * thing the gateway's blocking states are for. An organisation that has decided conformance is a
 * publishing requirement sets {@code skills-gateway.vetting.conformance.enforce}, under which the
 * same defects are {@code HIGH} and waivable like any other blocking finding.
 *
 * <p><b>What it cannot do.</b> It checks presence, type and shape. Whether a description actually
 * says what the skill does and when to use it — the thing that decides if an agent ever selects the
 * skill — is a judgement no deterministic rule makes, and this vetter does not pretend to.
 */
@Component
public class SkillConformanceVetter implements Vetter {

    private final SkillSpec spec;
    private final boolean enforce;

    public SkillConformanceVetter(SkillsGatewayProperties properties) {
        this.spec = SkillSpec.load();
        this.enforce = properties.vetting().conformance().enforce();
    }

    @Override
    public String name() {
        return "skill-conformance";
    }

    @Override
    public int order() {
        return 400;
    }

    /**
     * The pinned specification, a digest of its constraint table, and the posture in force. All
     * three can change the answer about unchanged content, so all three are part of the chain
     * identity a run records (GW_VETTING_0012).
     */
    @Override
    @Requirements({"GW_INGEST_0028"})
    public String version() {
        return spec.version() + "+mcp1+" + (enforce ? "enforce" : "advisory");
    }

    @Override
    public String description() {
        return "Validates every skill's SKILL.md frontmatter against the vendored " + spec.pin()
                + " Agent Skills specification: required fields, their constraints, and the name/directory"
                + " match. Structure only — whether a description is any good is not a check a rule can make."
                + (enforce ? " Enforcing: defects block." : " Advisory: defects warn, they do not block.");
    }

    @Override
    @Requirements({"GW_INGEST_0028", "GW_VETTING_0023"})
    public Verdict vet(SnapshotUnderVetting snapshot) {
        List<Finding> findings = new ArrayList<>();
        int[] counts = new int[2]; // {examined, unread}
        Map<String, SkillFrontmatter.Parsed> examined = new HashMap<>();
        try {
            snapshot.walk(SkillConformanceVetter::skillDefinition, (path, content) -> {
                String text = ContentRules.text(content);
                if (text == null) {
                    counts[1]++;
                    findings.add(new Finding(
                            "skill-not-scanned",
                            coverageSeverity(),
                            path,
                            content == null
                                    ? "SKILL.md exceeds the configured scan size limit and was not read,"
                                            + " so its conformance could not be checked"
                                    : "SKILL.md is binary and was not read, so its conformance"
                                            + " could not be checked"));
                    return;
                }
                counts[0]++;
                SkillFrontmatter.Parsed frontmatter = SkillFrontmatter.parse(text);
                for (SkillSpec.Defect defect : spec.validate(directoryOf(path), frontmatter)) {
                    findings.add(new Finding(defect.ruleId(), severityOf(defect), path, defect.message()));
                }
                examined.put(path, frontmatter);
            });
        } catch (IOException e) {
            // Reading the snapshot failed midway; the chain records this as an error, which blocks.
            throw new IllegalStateException("cannot read snapshot content", e);
        }
        findings.addAll(mcpDegraded(snapshot, examined));
        return Verdict.of(findings, summary(counts[0], counts[1]));
    }

    /**
     * What will not arrive over MCP (GW_VETTING_0073), for every skill MCP would serve and under the name
     * it serves it by, including a skill directory a plugin declares outside the {@code skills/} layout.
     * Always INFO and never through {@link #conformanceSeverity()}: the skill works over git, so enforce
     * mode must not raise it.
     */
    @Requirements({"GW_VETTING_0073"})
    private static List<Finding> mcpDegraded(
            SnapshotUnderVetting snapshot, Map<String, SkillFrontmatter.Parsed> examined) {
        McpDegradation degradation = new McpDegradation(snapshot);
        List<SkillLayout.Skill> served;
        try {
            served = degradation.served();
        } catch (IOException | RuntimeException e) {
            // Unreadable plugin declarations are the executable-surface vetter's finding, not this one's;
            // without them only the layout's own skills are known.
            served = examined.keySet().stream()
                    .sorted()
                    .map(path -> new SkillLayout.Skill(null, SkillLayout.rootOf(path), path))
                    .toList();
        }
        List<Finding> findings = new ArrayList<>();
        for (SkillLayout.Skill skill : served) {
            SkillFrontmatter.Parsed frontmatter = examined.containsKey(skill.skillMd())
                    ? examined.get(skill.skillMd())
                    : frontmatterOf(snapshot, skill.skillMd());
            if (frontmatter == null) {
                continue;
            }
            List<String> fields = McpDegradation.ignoredFields(frontmatter.fields());
            String shipped;
            try {
                shipped = degradation.shipped(skill.root());
            } catch (IOException | RuntimeException e) {
                shipped = null;
            }
            if (!fields.isEmpty() || shipped != null) {
                findings.add(new Finding(
                        "mcp-degraded",
                        Severity.INFO,
                        skill.skillMd(),
                        McpDegradation.message(skill.servedPath(), fields, shipped)));
            }
        }
        return findings;
    }

    /** A SKILL.md outside the layout the walk selects, or {@code null} when it cannot be read as text. */
    private static SkillFrontmatter.Parsed frontmatterOf(SnapshotUnderVetting snapshot, String path) {
        try {
            String text = ContentRules.text(snapshot.read(path));
            return text == null ? null : SkillFrontmatter.parse(text);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * A defect's severity is the posture, with one exception: a frontmatter key the pinned
     * specification does not define never rises above informational. The pin is a snapshot of a
     * moving document, and {@code metadata} exists precisely so clients can carry properties the
     * specification has no opinion about — so blocking on an unrecognised key would turn next
     * month's field into this month's blocked marketplace.
     */
    private Severity severityOf(SkillSpec.Defect defect) {
        return SkillSpec.FIELD_UNKNOWN.equals(defect.ruleId()) ? Severity.INFO : conformanceSeverity();
    }

    private Severity conformanceSeverity() {
        return enforce ? Severity.HIGH : Severity.MEDIUM;
    }

    /**
     * A SKILL.md the vetter could not read. Informational under the default posture, matching
     * the {@code file-not-scanned} convention the other vetters use; blocking under enforcement,
     * where "we could not check" must not read as "it conformed".
     */
    private Severity coverageSeverity() {
        return enforce ? Severity.HIGH : Severity.INFO;
    }

    /** What the vetter examined (GW_VETTING_0023), recorded even for a clean pass and for no skills at all. */
    private String summary(int examined, int unread) {
        return "scanned %d SKILL.md file(s) under <plugin source>/skills/ against the %s Agent Skills"
                        .formatted(examined, spec.pin())
                + " specification, vendored in this gateway and not fetched%s; posture: %s"
                        .formatted(
                                unread == 0 ? "" : " (%d unread as oversize or binary)".formatted(unread),
                                enforce ? "enforce" : "advisory");
    }

    /**
     * The specification's own layout, {@link SkillLayout#isSkillDefinition}: a skill is a directory under
     * a plugin's {@code skills/} holding a SKILL.md. Declared as the walk's selection so no other blob is
     * opened on this vetter's behalf (GW_VETTING_0030). Shape, not manifest: consulting the manifest
     * would let an upstream hide a skill from conformance by omitting its plugin.
     */
    static boolean skillDefinition(String path) {
        return SkillLayout.isSkillDefinition(path);
    }

    /** The skill's directory name — the value the specification requires {@code name} to equal. */
    private static String directoryOf(String path) {
        return SkillLayout.nameOf(path);
    }
}
