package dev.skillsgateway.server.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.skillsgateway.server.policy.CelPolicy;
import java.util.Set;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheBuilder;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.internal.storage.dfs.DfsRepositoryDescription;
import org.eclipse.jgit.internal.storage.dfs.InMemoryRepository;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.revwalk.RevWalk;
import org.junit.jupiter.api.Test;

/** Bounds on what an upstream or a policy author can make the gateway hold. */
class BoundsRegressionTests {

    @Test
    void a_tree_with_an_overlong_path_is_not_listed() throws Exception {
        try (InMemoryRepository repository = new InMemoryRepository(new DfsRepositoryDescription("bounds"));
                ObjectInserter inserter = repository.newObjectInserter();
                RevWalk walk = new RevWalk(repository)) {
            ObjectId blob = inserter.insert(Constants.OBJ_BLOB, new byte[0]);
            DirCache cache = DirCache.newInCore();
            DirCacheBuilder builder = cache.builder();
            DirCacheEntry entry = new DirCacheEntry(("d".repeat(200) + "/").repeat(30) + "f");
            entry.setFileMode(FileMode.REGULAR_FILE);
            entry.setObjectId(blob);
            builder.add(entry);
            builder.finish();
            ObjectId tree = cache.writeTree(inserter);
            inserter.flush();

            assertThatThrownBy(() -> BoundedTree.files(repository, walk.parseTree(tree)))
                    .hasMessageContaining("longer than");
        }
    }

    @Test
    void an_overlong_policy_expression_is_refused() {
        assertThatThrownBy(() -> CelPolicy.compile("true" + " && true".repeat(1_000)))
                .hasMessageContaining("longer than");
    }

    @Test
    void a_manifest_that_moves_the_plugin_root_is_refused() {
        ManifestPolicy policy = new ManifestPolicy(new ExternalSourceAdmission(
                true, Set.of("github"), Set.of(), Set.of("https"), 20, "https://github.com"));

        assertThat(policy.validate("{\"name\":\"m\",\"metadata\":{\"pluginRoot\":\"./x\"},\"plugins\":[]}".getBytes()))
                .contains("pluginRoot");
    }
}
