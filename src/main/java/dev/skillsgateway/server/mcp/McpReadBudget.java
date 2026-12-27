package dev.skillsgateway.server.mcp;

import io.github.reqstool.annotations.Requirements;
import io.modelcontextprotocol.modern.McpException;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Bounds the heap {@code resources/read} holds at once (GW_FACADE_0037). A read holds its file's bytes
 * and then a text or base64 copy of them, about {@link #HEAP_PER_BYTE} times the file, up to 16 MiB a
 * file, so unbounded parallel reads of large files could exhaust the heap.
 *
 * <p>Reads are admitted while their weight totals at most {@link #HEAP_BYTES}, and no one credential may
 * hold more than {@link #SHARES a quarter} of it, so one client reading large files cannot starve the
 * rest. A read that cannot be admitted within {@link #WAIT} is refused as an internal error. A file
 * heavier than a whole share takes all of it. Admission is not fair: a small read is admitted as soon as
 * there is room for it, rather than queueing behind a large one.
 */
@Requirements({"GW_FACADE_0037"})
final class McpReadBudget {

    static final long HEAP_BYTES = 192L * 1024 * 1024;
    static final int HEAP_PER_BYTE = 3;
    static final int SHARES = 4;
    static final Duration WAIT = Duration.ofSeconds(10);

    /** Permits are kibibytes, so the heaviest file's weight fits an {@code int}. */
    private static final long UNIT = 1024;

    private static final int MAX_QUEUED = 16;

    private final Semaphore permits;
    private final int capacity;
    private final int share;
    private final Duration wait;
    /**
     * One per identity with a read waiting or in flight, removed when its last read is done, so the map
     * holds only identities reading now.
     */
    private final ConcurrentHashMap<String, Share> shares = new ConcurrentHashMap<>();

    /** An identity's share, and how many of its reads are waiting for it or holding it. */
    private static final class Share {
        final Semaphore permits;
        int reads;

        Share(int permits) {
            this.permits = new Semaphore(permits);
        }
    }

    McpReadBudget() {
        this(HEAP_BYTES, WAIT);
    }

    McpReadBudget(long heapBytes, Duration wait) {
        this.capacity = (int) Math.ceilDiv(heapBytes, UNIT);
        this.share = Math.max(1, capacity / SHARES);
        this.permits = new Semaphore(capacity);
        this.wait = wait;
    }

    /** A read's share of the budget, given back when closed. */
    interface Lease extends AutoCloseable {
        @Override
        void close();
    }

    /** The weight of reading a file of {@code size} bytes for {@code principal}, waiting up to {@link #WAIT}. */
    Lease acquire(String principal, long size) {
        int weight = (int) Math.min(capacity, Math.max(1, Math.ceilDiv(size * HEAP_PER_BYTE, UNIT)));
        int own = Math.min(share, weight);
        Share mine = shares.compute(principal, (key, current) -> {
            Share entry = current == null ? new Share(share) : current;
            entry.reads++;
            return entry;
        });
        long deadline = System.nanoTime() + wait.toNanos();
        // Waiting reads hold request threads, so one identity may not queue without end.
        if (mine.reads > MAX_QUEUED) {
            done(principal);
            throw busy();
        }
        if (!tryAcquire(mine.permits, own, wait.toNanos())) {
            done(principal);
            throw busy();
        }
        if (!tryAcquire(permits, weight, Math.max(0, deadline - System.nanoTime()))) {
            mine.permits.release(own);
            done(principal);
            throw busy();
        }
        return () -> {
            permits.release(weight);
            mine.permits.release(own);
            done(principal);
        };
    }

    /** One read of {@code principal} is over; its share goes once none is left, its permits all returned. */
    private void done(String principal) {
        shares.computeIfPresent(principal, (key, entry) -> --entry.reads == 0 ? null : entry);
    }

    /** How many identities have a read waiting or in flight. */
    int identities() {
        return shares.size();
    }

    /** Whether the permits were acquired; an interrupted wait acquires none and keeps the interrupt. */
    private static boolean tryAcquire(Semaphore semaphore, int count, long nanos) {
        try {
            return semaphore.tryAcquire(count, nanos, TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static McpException busy() {
        return new McpException(-32603, "Too many large reads at once; try again");
    }
}
