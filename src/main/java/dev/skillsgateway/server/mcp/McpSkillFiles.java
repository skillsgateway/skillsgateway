package dev.skillsgateway.server.mcp;

import dev.skillsgateway.server.ingestion.SkillLayout;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * A served skill's files, keyed by their path relative to the skill directory, and the directories those
 * paths imply. Only a path held here can be read, so this is also what decides which URIs exist.
 */
public record McpSkillFiles(SortedMap<String, McpSkillIndex.SkillFile> byPath) {

    /** One entry of a directory: its name, and whether it is a directory itself. */
    public record Child(String name, boolean directory) {}

    public McpSkillFiles {
        byPath = Collections.unmodifiableSortedMap(new TreeMap<>(byPath));
    }

    /** Whether {@code relative} is the skill's own {@code SKILL.md}. */
    public static boolean isSkillMd(String relative) {
        return relative.equals(SkillLayout.SKILL_MD);
    }

    /** The path of {@code child} within the directory {@code relative} ({@code ""} for the root). */
    public static String childPath(String relative, String child) {
        return relative.isEmpty() ? child : relative + "/" + child;
    }

    public Optional<McpSkillIndex.SkillFile> get(String relative) {
        return Optional.ofNullable(byPath.get(relative));
    }

    /** Whether {@code relative} is the skill root ({@code ""}) or one of its subdirectories. */
    public boolean isDirectory(String relative) {
        if (relative.isEmpty()) {
            return true;
        }
        String prefix = relative + "/";
        SortedMap<String, McpSkillIndex.SkillFile> under = byPath.tailMap(prefix);
        return !under.isEmpty() && under.firstKey().startsWith(prefix);
    }

    /** The direct children of a directory, by name. */
    public List<Child> children(String relative) {
        String prefix = relative.isEmpty() ? "" : relative + "/";
        SortedMap<String, Boolean> names = new TreeMap<>();
        for (String file : byPath.tailMap(prefix).keySet()) {
            if (!file.startsWith(prefix)) {
                break;
            }
            String rest = file.substring(prefix.length());
            int slash = rest.indexOf('/');
            names.merge(slash < 0 ? rest : rest.substring(0, slash), slash >= 0, Boolean::logicalOr);
        }
        List<Child> children = new ArrayList<>(names.size());
        names.forEach((name, directory) -> children.add(new Child(name, directory)));
        return children;
    }
}
