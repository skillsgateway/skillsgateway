package dev.skillsgateway.server.mcp;

/** What a URI named: where the skill is served, the skill and the path within it, and its base URI. */
record McpTarget(McpSkillIndexes.Served served, McpSkillIndex.Located located, String base) {

    McpSkillIndex.Skill skill() {
        return located.skill();
    }

    String relative() {
        return located.relative();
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
