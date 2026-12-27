package dev.skillsgateway.server.approval;

import dev.skillsgateway.server.persistence.SnapshotRepository;
import dev.skillsgateway.server.storage.GitStorage;
import io.github.reqstool.annotations.Requirements;
import java.io.IOException;
import java.io.UncheckedIOException;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * Records the served commit IDs, and rewrites what was published with upstream history
 * (GW_FACADE_0045) before the web server accepts a request. A repository that cannot be rewritten
 * stops the start, because serving it would serve that history.
 */
@Component
public class ServedHistoryUpgrade implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(ServedHistoryUpgrade.class);

    private final GitStorage storage;

    public ServedHistoryUpgrade(GitStorage storage, SnapshotRepository snapshots) {
        this.storage = storage;
        storage.recordServedCommitsTo(snapshots::recordServedSha);
    }

    @Override
    @Requirements({"GW_FACADE_0045"})
    public void afterSingletonsInstantiated() {
        try {
            for (String marketplace : storage.marketplaces(GitStorage.Role.PUBLISHED)) {
                if (storage.rewriteUpstreamHistory(marketplace)) {
                    log.info("removed upstream history from what '{}' serves", marketplace);
                    storage.collectGarbage(GitStorage.Role.PUBLISHED, marketplace);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (GitAPIException e) {
            throw new IllegalStateException(e);
        }
    }
}
