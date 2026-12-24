package dev.skillsgateway.server.policy;

import io.github.reqstool.annotations.Requirements;
import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.representer.Representer;

/**
 * Parses a skill's SKILL.md YAML frontmatter. Two readers share it: the policy facts (GW_APPROVAL_0007),
 * which need the declared tools and must fail closed, and the conformance vetter (GW_INGEST_0028),
 * which needs the whole mapping and must never throw.
 *
 * <p>{@link #tools(String)} keeps the fail-closed contract: tools that cannot be read must never
 * read as "no tools", so every malformed shape — unterminated frontmatter, broken YAML, a
 * non-scalar tools value — raises {@link PolicyEvaluationException}, which the gate turns into a
 * denial. Absence is different from breakage: no frontmatter, or frontmatter without
 * {@code allowed-tools}, honestly declares no tools. {@link #parse(String)} is the same work
 * without the throwing: it reports breakage as a {@link Parsed#error()} for a caller whose job is
 * to describe the defect rather than refuse the content.
 *
 * <p>Parsing uses SnakeYAML's {@link SafeConstructor} (plain data types only, no arbitrary object
 * construction) with the resource limits below stated explicitly — this is hostile input from a
 * quarantined snapshot, and a limit that is inherited can be relaxed by a dependency upgrade
 * nobody reads.
 */
public final class SkillFrontmatter {

    private static final String DELIMITER = "---";
    private static final int MAX_TOOL_CHARACTERS = 16 * 1024;
    private static final String TOOLS_KEY = "allowed-tools";

    /** Refuses an alias bomb ("billion laughs"): SnakeYAML's own default, restated so it stays. */
    private static final int MAX_ALIASES = 50;

    /** Refuses a nesting bomb. Likewise SnakeYAML's default, restated. */
    private static final int MAX_NESTING_DEPTH = 50;

    /**
     * Bounds the document before it is parsed. Tighter than SnakeYAML's 3 MiB default and
     * unreachable on either caller's path: the policy facts refuse a SKILL.md over 256 KiB before
     * parsing it, and the vetting walk hands over nothing above {@code max-file-bytes} (1 MiB).
     */
    private static final int MAX_CODE_POINTS = 1024 * 1024;

    private SkillFrontmatter() {}

    /**
     * One SKILL.md's frontmatter: its fields, or why they could not be read.
     *
     * @param fields the frontmatter mapping, or {@code null} when the document carries no
     *     frontmatter block at all or when reading it failed
     * @param error why the block could not be read, or {@code null} when there was nothing wrong
     */
    public record Parsed(Map<String, Object> fields, String error) {

        /** No frontmatter block at all — an honest absence, not a defect. */
        public boolean absent() {
            return fields == null && error == null;
        }

        /** The block exists but could not be read as a YAML mapping. */
        public boolean malformed() {
            return error != null;
        }
    }

    /**
     * The frontmatter of one SKILL.md. Never throws: an unreadable block comes back as
     * {@link Parsed#error()} so a caller can report it rather than refuse the whole snapshot.
     */
    @Requirements({"GW_INGEST_0079"})
    public static Parsed parse(String skillMarkdown) {
        String frontmatter;
        try {
            frontmatter = frontmatterOf(skillMarkdown);
        } catch (PolicyEvaluationException e) {
            return new Parsed(null, e.getMessage());
        }
        if (frontmatter == null) {
            return new Parsed(null, null);
        }
        Object document;
        try {
            // Decided on the node graph, before anything is built: constructing a mapping hashes its
            // keys, and a collection key built from aliases does not finish (GW_INGEST_0079).
            if (hasCollectionKey(new Yaml(
                            new SafeConstructor(loaderOptions()),
                            new Representer(new DumperOptions()),
                            new DumperOptions(),
                            loaderOptions())
                    .compose(new StringReader(frontmatter)))) {
                return new Parsed(null, "SKILL.md frontmatter has a mapping key that is not a scalar");
            }
            document = new Yaml(new SafeConstructor(loaderOptions())).load(frontmatter);
        } catch (RuntimeException e) {
            return new Parsed(null, "malformed SKILL.md frontmatter: " + e.getMessage());
        }
        if (document == null) {
            return new Parsed(Map.of(), null);
        }
        if (!(document instanceof Map<?, ?> mapping)) {
            return new Parsed(null, "SKILL.md frontmatter is not a YAML mapping");
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : mapping.entrySet()) {
            fields.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return new Parsed(Collections.unmodifiableMap(fields), null);
    }

    /** Whether any mapping of the graph is keyed by a collection; each node is visited once. */
    private static boolean hasCollectionKey(Node document) {
        Deque<Node> pending = new ArrayDeque<>();
        Set<Node> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        if (document != null) {
            pending.add(document);
        }
        while (!pending.isEmpty()) {
            Node node = pending.pop();
            if (!seen.add(node)) {
                continue;
            }
            if (node instanceof MappingNode mapping) {
                for (NodeTuple entry : mapping.getValue()) {
                    if (!(entry.getKeyNode() instanceof ScalarNode)) {
                        return true;
                    }
                    pending.add(entry.getValueNode());
                }
            } else if (node instanceof SequenceNode sequence) {
                pending.addAll(sequence.getValue());
            }
        }
        return false;
    }

    /** The declared tools of one SKILL.md, empty when none are declared. */
    public static List<String> tools(String skillMarkdown) {
        Parsed parsed = parse(skillMarkdown);
        if (parsed.malformed()) {
            throw new PolicyEvaluationException(parsed.error());
        }
        if (parsed.absent()) {
            return List.of();
        }
        Object declared = parsed.fields().get(TOOLS_KEY);
        if (declared == null) {
            return List.of();
        }
        // Aliases repeat one long string as many tools as the list is long (GW_INGEST_0081).
        long characters = declared instanceof List<?> items
                ? items.stream()
                        .mapToLong(item -> item instanceof String text ? text.length() : 1)
                        .sum()
                : declared instanceof String text ? text.length() : 0;
        if (characters > MAX_TOOL_CHARACTERS) {
            throw new PolicyEvaluationException(
                    "%s is longer than %d characters".formatted(TOOLS_KEY, MAX_TOOL_CHARACTERS));
        }
        if (declared instanceof List<?> list) {
            List<String> tools = new ArrayList<>(list.size());
            for (Object item : list) {
                if (!(item instanceof String || item instanceof Number || item instanceof Boolean)) {
                    throw new PolicyEvaluationException("%s entries must be scalars".formatted(TOOLS_KEY));
                }
                tools.addAll(splitOutsideParentheses(item.toString()));
            }
            return List.copyOf(tools);
        }
        if (declared instanceof String separated) {
            return splitOutsideParentheses(separated);
        }
        throw new PolicyEvaluationException("%s must be a list or a separated string".formatted(TOOLS_KEY));
    }

    private static LoaderOptions loaderOptions() {
        LoaderOptions options = new LoaderOptions();
        options.setMaxAliasesForCollections(MAX_ALIASES);
        options.setNestingDepthLimit(MAX_NESTING_DEPTH);
        options.setCodePointLimit(MAX_CODE_POINTS);
        return options;
    }

    /**
     * The YAML between the opening and closing {@code ---} lines, or null when the document does
     * not open with one. An opened but never closed frontmatter is malformed, not absent.
     */
    private static String frontmatterOf(String markdown) {
        char byteOrderMark = 0xFEFF;
        String text = !markdown.isEmpty() && markdown.charAt(0) == byteOrderMark ? markdown.substring(1) : markdown;
        int firstLineEnd = text.indexOf('\n');
        if (firstLineEnd < 0 || !text.substring(0, firstLineEnd).stripTrailing().equals(DELIMITER)) {
            return null;
        }
        int bodyStart = text.indexOf('\n') + 1;
        String[] lines = text.substring(bodyStart).split("\r?\n", -1);
        StringBuilder frontmatter = new StringBuilder();
        for (String line : lines) {
            if (line.strip().equals(DELIMITER)) {
                return frontmatter.toString();
            }
            frontmatter.append(line).append('\n');
        }
        throw new PolicyEvaluationException("SKILL.md frontmatter is never closed");
    }

    /**
     * Splits a tools declaration on commas and whitespace at top level only (GW_APPROVAL_0007): the
     * Agent Skills form is space-separated, and a separator inside parentheses —
     * {@code Bash(git add:*, git commit:*)} — belongs to the tool, not the list.
     */
    @Requirements({"GW_APPROVAL_0007"})
    private static List<String> splitOutsideParentheses(String declaration) {
        List<String> tools = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < declaration.length(); i++) {
            char c = declaration.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                if (depth == 0) {
                    throw new PolicyEvaluationException("allowed-tools has an unmatched parenthesis");
                }
                depth--;
            }
            if ((c == ',' || Character.isWhitespace(c)) && depth == 0) {
                append(tools, current);
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        if (depth != 0) {
            // It would swallow every tool named after it.
            throw new PolicyEvaluationException("allowed-tools has an unmatched parenthesis");
        }
        append(tools, current);
        return List.copyOf(tools);
    }

    private static void append(List<String> tools, StringBuilder current) {
        String tool = current.toString().trim();
        if (!tool.isEmpty()) {
            tools.add(tool);
        }
    }
}
