package dev.skillsgateway.server.mcp;

import static dev.skillsgateway.server.mcp.McpWithheldSkill.INVALID_FRONTMATTER;
import static dev.skillsgateway.server.mcp.McpWithheldSkill.INVALID_PATH;
import static dev.skillsgateway.server.mcp.McpWithheldSkill.NAME_MISMATCH;
import static dev.skillsgateway.server.mcp.McpWithheldSkill.TOO_LARGE;
import static dev.skillsgateway.server.mcp.McpWithheldSkill.TOO_MANY_FILES;
import static dev.skillsgateway.server.mcp.McpWithheldSkill.URI_COLLISION;

import dev.skillsgateway.server.ingestion.BoundedTree;
import dev.skillsgateway.server.ingestion.PluginComponents;
import dev.skillsgateway.server.ingestion.SkillLayout;
import dev.skillsgateway.server.policy.SkillFrontmatter;
import io.github.reqstool.annotations.Requirements;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.SortedMap;
import java.util.regex.Pattern;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectReader;

/** Which skills MCP withholds, and why (GW_FACADE_0041). */
final class McpSkillPolicy {

    /** The extension's per-skill limits. */
    static final int MAX_FILES = 512;

    static final long MAX_BYTES = 16L * 1024 * 1024;

    /** The Agent Skills naming rule the extension requires of a skill's name. */
    private static final Pattern SKILL_NAME = Pattern.compile("^(?!.*--)[a-z0-9]([a-z0-9-]{0,62}[a-z0-9])?$");

    /** A plugin name usable as a URI segment, the first of which is the URI's authority. */
    private static final Pattern PREFIX = Pattern.compile("^[A-Za-z0-9]([A-Za-z0-9._-]{0,62}[A-Za-z0-9])?$");

    private McpSkillPolicy() {}

    /** A skill served with its frontmatter written as JSON, or withheld for one of the reasons. */
    sealed interface Verdict {}

    record Accepted(Map<String, Object> frontmatter) implements Verdict {}

    record Withheld(String reason) implements Verdict {}

    /**
     * The verdict on one skill. The limits come first, so a skill over them is reported for the limit
     * whatever else is wrong with it, and its {@code SKILL.md} is read only once it is within them.
     *
     * @param files the skill's files, keyed by their full path
     * @param served the paths of the skills already accepted
     */
    @Requirements({"GW_FACADE_0041"})
    static Verdict check(
            ObjectReader reader,
            SkillLayout.Skill skill,
            SortedMap<String, BoundedTree.Entry> files,
            NavigableSet<String> served)
            throws IOException {
        if (files.size() > MAX_FILES) {
            return new Withheld(TOO_MANY_FILES);
        }
        long total = 0;
        for (BoundedTree.Entry file : files.values()) {
            total += reader.getObjectSize(file.id(), Constants.OBJ_BLOB);
            if (total > MAX_BYTES) {
                return new Withheld(TOO_LARGE);
            }
        }
        // A file no URI can name would be listed with a digest that no read can ever verify.
        int prefix = skill.directory().length() + 1;
        for (String path : files.keySet()) {
            if (!McpUris.isServable(path.substring(prefix))) {
                return new Withheld(INVALID_PATH);
            }
        }
        // Far past any real instruction file, and parsed whole.
        if (reader.getObjectSize(files.get(skill.skillMd()).id(), Constants.OBJ_BLOB)
                > PluginComponents.MAX_DECLARATION_BYTES) {
            return new Withheld(TOO_LARGE);
        }
        byte[] skillMd =
                reader.open(files.get(skill.skillMd()).id(), Constants.OBJ_BLOB).getCachedBytes(Integer.MAX_VALUE);
        SkillFrontmatter.Parsed parsed = SkillFrontmatter.parse(new String(skillMd, StandardCharsets.UTF_8));
        if (parsed.malformed()
                || parsed.absent()
                || !(parsed.fields().get("name") instanceof String name)
                || !(parsed.fields().get("description") instanceof String)) {
            return new Withheld(INVALID_FRONTMATTER);
        }
        if (!name.equals(skill.name())
                || !SKILL_NAME.matcher(name).matches()
                || (skill.plugin() != null && !PREFIX.matcher(skill.plugin()).matches())) {
            return new Withheld(NAME_MISMATCH);
        }
        if (collides(skill.qualifiedPath(), served)) {
            return new Withheld(URI_COLLISION);
        }
        // A frontmatter whose anchors make it contain itself parses, but has no JSON form to serve.
        Optional<Map<String, Object>> json = McpFrontmatterJson.of(parsed.fields());
        return json.<Verdict>map(Accepted::new).orElseGet(() -> new Withheld(INVALID_FRONTMATTER));
    }

    /**
     * Whether {@code path} equals, contains or sits inside a path already served, which would make one
     * URI name two files. Only its ancestors and its first successor can, so the scan is logarithmic.
     */
    static boolean collides(String path, NavigableSet<String> served) {
        if (served.contains(path)) {
            return true;
        }
        for (int slash = path.indexOf('/'); slash > 0; slash = path.indexOf('/', slash + 1)) {
            if (served.contains(path.substring(0, slash))) {
                return true;
            }
        }
        String under = served.ceiling(path + "/");
        return under != null && under.startsWith(path + "/");
    }
}
