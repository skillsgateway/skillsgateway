package dev.skillsgateway.server.sync;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class SyncConfig {

    /**
     * A forge expects its delivery answered in seconds, while an upstream fetch can take longer, so
     * triggers are queued rather than run in the request (GW_INGEST_0012). A few threads, so one slow
     * upstream does not hold up the rest; ingestion itself takes one marketplace at a time.
     */
    @Bean(destroyMethod = "shutdownNow")
    public ExecutorService syncWebhookExecutor() {
        return Executors.newFixedThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "sync-webhook-ingest");
            thread.setDaemon(true);
            return thread;
        });
    }
}
