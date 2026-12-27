package dev.skillsgateway.server;

import static org.assertj.core.api.Assertions.assertThat;

import dev.skillsgateway.server.approval.RevocationService;
import dev.skillsgateway.server.persistence.Snapshot;
import dev.skillsgateway.server.persistence.SnapshotRepository;
import io.github.reqstool.annotations.SVCs;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** A clone holds approved commits only (GW_FACADE_0045). */
class ServedHistoryTests extends AbstractGatewayTest {

    @Autowired
    private RevocationService revocationService;

    @Autowired
    private SnapshotRepository snapshots;

    @Test
    @SVCs({"SVC_GW_FACADE_0053"})
    void a_clone_holds_neither_unapproved_nor_revoked_commits() throws Exception {
        String name = uniqueName("history");
        Path upstream = createUpstream(DEFAULT_MANIFEST);
        Registered registered = registerAndIngest(name, upstream);
        Snapshot first = approve(registered.snapshot().id());
        String neverApproved = addUpstreamCommit(upstream, "never-approved");
        addUpstreamCommit(upstream, "second");
        Snapshot second =
                approve(ingestionService.ingest(registered.marketplace(), null).id());
        String url = facadeUrl(name, newPat());

        Path clone = newWorkDir("history-clone");
        assertThat(gitClone(url, clone).exitCode()).isZero();
        String servedSecond = headSha(clone);
        assertThat(approvedHeadSha(clone)).isEqualTo(second.sha());
        assertThat(servedSecond).isNotEqualTo(second.sha());
        for (String hidden : List.of(neverApproved, first.sha(), second.sha())) {
            assertThat(git(clone, "cat-file", "-e", hidden).exitCode())
                    .as(hidden)
                    .isNotZero();
            assertThat(git(clone, "fetch", url, hidden).exitCode()).as(hidden).isNotZero();
        }
        assertThat(git(clone, "rev-list", "--count", "HEAD").output().strip()).isEqualTo("2");

        revocationService.revoke(first.id(), "bad", RevocationService.ServeAfter.NOTHING, "root");

        Path after = newWorkDir("history-clone-after");
        assertThat(gitClone(url, after).exitCode()).isZero();
        assertThat(git(after, "rev-list", "--count", "HEAD").output().strip()).isEqualTo("1");
        assertThat(approvedHeadSha(after)).isEqualTo(second.sha());
        // Every ID ever served for the snapshot is remembered, so a holder of either is answered.
        assertThat(snapshots.heldContent(List.of(
                        new SnapshotRepository.MarketplaceSha(name, servedSecond),
                        new SnapshotRepository.MarketplaceSha(name, headSha(after)),
                        new SnapshotRepository.MarketplaceSha(name, second.sha()))))
                .hasSize(3)
                .allMatch(SnapshotRepository.HeldContent::approved);
    }
}
