package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;

import dev.skillsgateway.server.catalog.CatalogService;
import dev.skillsgateway.server.persistence.Snapshot;
import dev.skillsgateway.server.storage.GitStorage;
import io.github.reqstool.annotations.SVCs;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.lib.Repository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * What the fetch facade puts on the wire, asserted as a stated set rather than as a consequence of
 * whatever a repository happens to hold.
 *
 * <p>The two tests here have different jobs. The snapshot-ref test is a characterization: fetching
 * an approved snapshot by name is deliberate, documented behaviour, and the test exists so an
 * advertisement allowlist cannot silently over-restrict. The catalog-ref test is the exposure: the
 * catalog repository is served by the ordinary facade, its internal scaffolding refs live in it, and
 * nothing but a discarded prune result keeps them off the wire.
 *
 * <p>This suite used to declare {@code skills-gateway.catalog.name=catalog}, which is the value
 * {@code SkillsGatewayProperties.Catalog} substitutes for an unset name. It configured nothing and
 * cost a whole application context, so it is gone and the catalog is reached by the same default
 * name it always had. Every assertion below is scoped to a marketplace this suite named itself, or
 * to a reference it wrote itself, so the shared context is not something they can see.
 */
class RefAdvertisementTests extends AbstractGatewayTest {

    /** One line of {@code git ls-remote} output: an object id, a tab, a ref name. */
    private static final Pattern ADVERTISED_REF = Pattern.compile("\\p{XDigit}{40,64}\t\\S+");

    @Autowired
    private GitStorage storage;

    @Autowired
    private CatalogService catalogService;

    @Test
    @SVCs({"SVC_GW_FACADE_0016"})
    void an_approved_snapshot_stays_fetchable_by_name() throws Exception {
        String name = uniqueName("corp");
        Registered registered = registerAndIngest(name, createUpstream(DEFAULT_MANIFEST));
        Snapshot approved = approve(registered.snapshot().id());

        String url = facadeUrl(name, newPat());
        GitResult lsRemote = git(null, "ls-remote", url);

        assertThat(lsRemote.exitCode()).as(lsRemote.output()).isZero();
        assertThat(lsRemote.output())
                .as("the pinned snapshot ref is advertised in its own right")
                .contains("refs/snapshots/" + approved.sha());

        Path fresh = newWorkDir("fetch-by-name");
        Git.init().setDirectory(fresh.toFile()).setInitialBranch("main").call().close();
        GitResult fetch = git(fresh, "fetch", url, "refs/snapshots/" + approved.sha());
        assertThat(fetch.exitCode()).as(fetch.output()).isZero();

        // The advertised set is stated, not sampled: anything new appearing here is a decision
        // someone has to make on purpose. Only "<sha>\t<ref>" lines are the advertisement; the
        // output also carries git's stderr, where git prints "warning: redirecting to ..." once
        // libcurl's effective URL (credentials included, after the 401 retry) differs from the URL
        // it asked for. The facade answers 401 then 200 and issues no redirect (#693).
        List<String> refs = lsRemote.output()
                .lines()
                .filter(line -> ADVERTISED_REF.matcher(line).matches())
                .map(line -> line.split("\t")[1])
                .toList();
        assertThat(refs).as("the advertisement in %s", lsRemote.output()).isNotEmpty();
        assertThat(refs)
                .as("the whole advertised surface")
                .allSatisfy(ref -> assertThat(ref)
                        .satisfiesAnyOf(
                                advertised -> assertThat(advertised).isEqualTo("HEAD"),
                                advertised -> assertThat(advertised).isEqualTo("refs/heads/main"),
                                advertised -> assertThat(advertised).startsWith("refs/snapshots/")));
    }

    @Test
    @SVCs({"SVC_GW_FACADE_0016"})
    void a_staging_ref_is_never_advertised() throws Exception {
        String name = uniqueName("corp");
        Registered registered = registerAndIngest(name, createUpstream(DEFAULT_MANIFEST));
        Snapshot approved = approve(registered.snapshot().id());

        // Publication stages objects here before it commits to serving them, so whatever a crash
        // leaves in this namespace must be invisible on the wire -- that is what lets the transfer
        // happen before the transition rather than as its side effect.
        String staging = GitStorage.STAGING_REF_PREFIX + approved.sha();
        try (Repository published = storage.published(name)) {
            RefUpdate leftover = published.updateRef(staging);
            leftover.setNewObjectId(published.resolve(GitStorage.SERVED_REF));
            leftover.setForceUpdate(true);
            assertThat(leftover.forceUpdate()).isIn(RefUpdate.Result.NEW, RefUpdate.Result.FORCED);
        }

        GitResult lsRemote = git(null, "ls-remote", facadeUrl(name, newPat()));

        assertThat(lsRemote.exitCode()).as(lsRemote.output()).isZero();
        assertThat(lsRemote.output()).doesNotContain(staging);
    }

    @Test
    @SVCs({"SVC_GW_FACADE_0016"})
    void no_internal_catalog_ref_is_advertised() throws Exception {
        String name = uniqueName("corp");
        Registered registered = registerAndIngest(name, createUpstream(DEFAULT_MANIFEST));
        approve(registered.snapshot().id());
        catalogService.rebuild();

        // A prune whose result was refused leaves exactly this residue behind. Written directly so
        // the assertion is about what the facade advertises, not about how the ref came to exist.
        String leftover = "refs/catalog/" + name;
        try (Repository catalog = storage.published("catalog")) {
            ObjectId tip = catalog.resolve("refs/heads/main");
            assertThat(tip)
                    .as("the catalog serves a tip to hang the residue off")
                    .isNotNull();
            RefUpdate residue = catalog.updateRef(leftover);
            residue.setNewObjectId(tip);
            residue.setForceUpdate(true);
            assertThat(residue.forceUpdate()).isIn(RefUpdate.Result.NEW, RefUpdate.Result.FORCED);
        }

        GitResult lsRemote = git(null, "ls-remote", facadeUrl("catalog", newPat()));

        assertThat(lsRemote.exitCode()).as(lsRemote.output()).isZero();
        assertThat(lsRemote.output())
                .as("only the served tip belongs on the wire; scaffolding refs do not")
                .doesNotContain(leftover);
    }
}
