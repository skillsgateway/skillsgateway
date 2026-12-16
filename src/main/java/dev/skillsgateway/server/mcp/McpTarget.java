package dev.skillsgateway.server.mcp;

import java.util.Optional;

/** What a URI named: where the skill is served, the skill and the path within it, and its base URI. */
record McpTarget(McpSkillIndexes.Served served, McpSkillIndex.Located located, String base) {

    McpSkillIndex.Skill skill() {
        return located.skill();
    }

    String relative() {
        return located.relative();
    }

    /** Whether the URI named the skill's own {@code SKILL.md}. */
    boolean isSkillMd() {
        return McpSkillFiles.isSkillMd(relative());
    }

    /** The file the URI named, if it names one. */
    Optional<McpSkillIndex.SkillFile> file() {
        return skill().files().get(relative());
    }

    boolean isDirectory() {
        return skill().files().isDirectory(relative());
    }

    /** The path of {@code child} within the directory the URI named. */
    String childPath(String child) {
        return McpSkillFiles.childPath(relative(), child);
    }

    /** The URI of {@code relative} within the skill ({@code ""} for the skill's root). */
    String uri(String relative) {
        return relative.isEmpty() ? base : base + "/" + relative;
    }

    /** The ledger's detail: the skill, and the path within it ({@code .} for its root). */
    String detail() {
        return "skill=" + skill().path() + " path=" + (relative().isEmpty() ? "." : relative());
    }
}
