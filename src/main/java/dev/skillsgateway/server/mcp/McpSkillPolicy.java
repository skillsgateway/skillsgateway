package dev.skillsgateway.server.mcp;

import dev.skillsgateway.server.ingestion.BoundedTree;
import dev.skillsgateway.server.ingestion.SkillLayout;
import dev.skillsgateway.server.policy.SkillFrontmatter;
import io.github.reqstool.annotations.Requirements;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.regex.Pattern;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectReader;

/** Which skills MCP withholds, and why (GW_FACADE_0041). */
final class McpSkillPolicy {

    /** The extension's per-skill limits. */
    static final int MAX_FILES = 512;

    static final long MAX_BYTES = 16L * 1024 * 1024;

    static final String TOO_MANY_FILES = "too-many-files";
    static final String TOO_LARGE = "too-large";
    static final String NAME_MISMATCH = "name-mismatch";
    static final String INVALID_FRONTMATTER = "invalid-frontmatter";
    static final String URI_COLLISION = "uri-collision";

    /** The Agent Skills naming rule the extension requires of a skill's name. */
    private static final Pattern SKILL_NAME = Pattern.compile("^(?!.*--)[a-z0-9]([a-z0-9-]{0,62}[a-z0-9])?$");

    /** A plugin name usable as a URI segment, the first of which is the URI's authority. */
    private static final Pattern PREFIX = Pattern.compile("^[A-Za-z0-9]([A-Za-z0-9._-]{0,62}[A-Za-z0-9])?$");

    private McpSkillPolicy() {}

    /** Why a skill is withheld, or the frontmatter it is served with: exactly one is non-null. */
    record Verdict(String withheld, Map<String, Object> frontmatter) {

        static Verdict withhold(String reason) {
            return new Verdict(reason, null);
        }
    }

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
            Set<String> served)
            throws IOException {
        if (files.size() > MAX_FILES) {
            return Verdict.withhold(TOO_MANY_FILES);
        }
        long total = 0;
        for (BoundedTree.Entry file : files.values()) {
            total += reader.getObjectSize(file.id(), Constants.OBJ_BLOB);
            if (total > MAX_BYTES) {
                return Verdict.withhold(TOO_LARGE);
            }
        }
        byte[] skillMd =
                reader.open(files.get(skill.skillMd()).id(), Constants.OBJ_BLOB).getCachedBytes(Integer.MAX_VALUE);
        SkillFrontmatter.Parsed parsed = SkillFrontmatter.parse(new String(skillMd, StandardCharsets.UTF_8));
        if (parsed.malformed()
                || parsed.absent()
                || !(parsed.fields().get("name") instanceof String name)
                || !(parsed.fields().get("description") instanceof String)) {
            return Verdict.withhold(INVALID_FRONTMATTER);
        }
        if (!name.equals(skill.name())
                || !SKILL_NAME.matcher(name).matches()
                || (skill.plugin() != null && !PREFIX.matcher(skill.plugin()).matches())) {
            return Verdict.withhold(NAME_MISMATCH);
        }
        // A path equal to, or a directory of, one already served would make a URI name two files.
        String path = skill.servedPath();
        for (String other : served) {
            if (other.equals(path) || other.startsWith(path + "/") || path.startsWith(other + "/")) {
                return Verdict.withhold(URI_COLLISION);
            }
        }
        return new Verdict(null, parsed.fields());
    }
}
