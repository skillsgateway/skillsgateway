package dev.skillsgateway.server.mcp;

import io.github.reqstool.annotations.Requirements;
import io.modelcontextprotocol.modern.McpException;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Bounds the file content {@code resources/read} holds at once (GW_FACADE_0037). A read holds its file's
 * bytes and then a text or base64 copy of them, up to 16 MiB a file, so unbounded parallel reads of large
 * files could exhaust the heap. Reads are admitted while the files being read total at most
 * {@link #BYTES}; one that cannot be admitted within {@link #WAIT} is refused as an internal error. A
 * file larger than the whole budget takes all of it.
 */
@Requirements({"GW_FACADE_0037"})
final class McpReadBudget {

    static final long BYTES = 64L * 1024 * 1024;
    static final Duration WAIT = Duration.ofSeconds(10);

    /** Permits are kibibytes, so the largest file's share fits an {@code int}. */
    private static final long UNIT = 1024;

    private final Semaphore permits;
    private final int capacity;
    private final Duration wait;

    McpReadBudget() {
        this(BYTES, WAIT);
    }

    McpReadBudget(long bytes, Duration wait) {
        this.capacity = (int) Math.ceilDiv(bytes, UNIT);
        this.permits = new Semaphore(capacity, true);
        this.wait = wait;
    }

    /** A read's share of the budget, given back when closed. */
    interface Lease extends AutoCloseable {
        @Override
        void close();
    }

    /** The share for a file of {@code size} bytes, waiting up to {@link #WAIT} for it. */
    Lease acquire(long size) {
        int wanted = (int) Math.min(capacity, Math.max(1, Math.ceilDiv(size, UNIT)));
        try {
            if (!permits.tryAcquire(wanted, wait.toMillis(), TimeUnit.MILLISECONDS)) {
                throw busy();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw busy();
        }
        return () -> permits.release(wanted);
    }

    private static McpException busy() {
        return new McpException(-32603, "Too many large reads at once; try again");
    }
}
