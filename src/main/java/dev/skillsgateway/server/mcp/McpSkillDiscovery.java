package dev.skillsgateway.server.mcp;

import dev.skillsgateway.server.ingestion.BoundedTree;
import dev.skillsgateway.server.ingestion.PluginComponents;
import dev.skillsgateway.server.ingestion.SkillLayout;
import io.github.reqstool.annotations.Requirements;
import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.NavigableMap;
import java.util.SortedMap;
import java.util.TreeMap;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;

/**
 * The files of one commit that MCP can serve, and the skills among them as {@link SkillLayout} finds them
 * (GW_FACADE_0037).
 */
final class McpSkillDiscovery {

    private McpSkillDiscovery() {}

    /** The commit's regular files by path, and its skills in the order they claim URIs. */
    record Discovered(NavigableMap<String, BoundedTree.Entry> files, List<SkillLayout.Skill> skills) {

        /** The files under a skill's directory, keyed by their full path. */
        SortedMap<String, BoundedTree.Entry> filesOf(SkillLayout.Skill skill) {
            String prefix = skill.directory() + "/";
            // '0' is the character after '/', so the range is exactly the paths under the directory.
            return files.subMap(prefix, skill.directory() + '0');
        }
    }

    @Requirements({"GW_FACADE_0037"})
    static Discovered discover(Repository repository, ObjectReader reader, String sha) throws IOException {
        NavigableMap<String, BoundedTree.Entry> files = new TreeMap<>();
        try (RevWalk walk = new RevWalk(reader)) {
            RevCommit commit = walk.parseCommit(ObjectId.fromString(sha));
            for (BoundedTree.Entry entry : BoundedTree.files(repository, commit.getTree())) {
                // A symbolic link or a submodule is not file content a client can verify.
                if (entry.mode() == FileMode.REGULAR_FILE || entry.mode() == FileMode.EXECUTABLE_FILE) {
                    files.put(entry.path(), entry);
                }
            }
        }
        TreeFiles tree = new TreeFiles(reader, files);
        return new Discovered(files, SkillLayout.skills(tree, SkillLayout.manifest(tree)));
    }

    /** {@link PluginComponents.Files} over the regular files of the commit, capped as ingestion caps them. */
    private record TreeFiles(ObjectReader reader, NavigableMap<String, BoundedTree.Entry> files)
            implements PluginComponents.Files {

        @Override
        public Collection<String> paths() {
            return files.keySet();
        }

        @Override
        public byte[] read(String path) throws IOException {
            BoundedTree.Entry entry = files.get(path);
            if (entry == null
                    || reader.getObjectSize(entry.id(), Constants.OBJ_BLOB) > PluginComponents.MAX_DECLARATION_BYTES) {
                return null;
            }
            return reader.open(entry.id(), Constants.OBJ_BLOB).getCachedBytes(Integer.MAX_VALUE);
        }
    }
}
