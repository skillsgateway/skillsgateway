package dev.skillsgateway.server.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.modelcontextprotocol.modern.McpException;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * Large reads share a bounded budget of heap, weighted at {@link McpReadBudget#HEAP_PER_BYTE} times the
 * file, of which one identity may hold a quarter (GW_FACADE_0037).
 */
class McpReadBudgetTests {

    private static final long MIB = 1024 * 1024;

    /** 96 MiB of heap: four shares of 24 MiB, each one 8 MiB file at three times its size. */
    private static McpReadBudget budget() {
        return new McpReadBudget(96 * MIB, Duration.ofMillis(50));
    }

    private static void refused(Runnable read, String why) {
        assertThatThrownBy(read::run)
                .as(why)
                .isInstanceOf(McpException.class)
                .satisfies(e -> assertThat(((McpException) e).error().code()).isEqualTo(-32603));
    }

    @Test
    void one_identity_cannot_hold_more_than_its_share_while_others_still_read() {
        McpReadBudget budget = budget();
        try (McpReadBudget.Lease alice = budget.acquire("alice", 8 * MIB)) {
            refused(() -> budget.acquire("alice", 1), "alice's share is spent, so her next read waits and is refused");
            try (McpReadBudget.Lease bob = budget.acquire("bob", 8 * MIB)) {
                assertThat(bob).as("another identity reads from its own share").isNotNull();
            }
        }
        budget.acquire("alice", 8 * MIB).close();
    }

    @Test
    void reads_are_admitted_while_their_weight_fits_and_refused_once_the_wait_runs_out() {
        McpReadBudget budget = budget();
        McpReadBudget.Lease alice = budget.acquire("alice", 8 * MIB);
        McpReadBudget.Lease bob = budget.acquire("bob", 8 * MIB);
        McpReadBudget.Lease carol = budget.acquire("carol", 8 * MIB);
        McpReadBudget.Lease dave = budget.acquire("dave", 8 * MIB);
        refused(() -> budget.acquire("eve", 1), "the whole budget is spent, so even a small read is refused");

        alice.close();
        budget.acquire("eve", MIB).close();
        bob.close();
        carol.close();
        dave.close();
    }

    @Test
    void a_file_heavier_than_a_share_takes_the_share_and_its_weight_of_the_budget() {
        McpReadBudget budget = budget();
        try (McpReadBudget.Lease larger = budget.acquire("alice", 64 * MIB)) {
            assertThat(larger)
                    .as("a file heavier than the whole budget takes all of it, not forever")
                    .isNotNull();
            refused(() -> budget.acquire("bob", 0), "nothing is left for anyone while it is read");
        }
        budget.acquire("bob", 32 * MIB).close();
    }

    @Test
    void an_identity_is_held_only_while_it_has_a_read_waiting_or_in_flight() {
        McpReadBudget budget = budget();
        McpReadBudget.Lease first = budget.acquire("alice", MIB);
        McpReadBudget.Lease second = budget.acquire("alice", MIB);
        McpReadBudget.Lease bob = budget.acquire("bob", MIB);
        assertThat(budget.identities()).isEqualTo(2);

        first.close();
        assertThat(budget.identities()).as("alice still has a read in flight").isEqualTo(2);
        second.close();
        bob.close();
        assertThat(budget.identities())
                .as("nothing is kept for an identity that is not reading")
                .isZero();

        try (McpReadBudget.Lease all = budget.acquire("alice", 8 * MIB)) {
            refused(() -> budget.acquire("alice", 1), "alice's share is spent");
            assertThat(budget.identities())
                    .as("the refused read left nothing behind")
                    .isEqualTo(1);
        }
        assertThat(budget.identities()).isZero();
    }

    @Test
    void an_interrupted_wait_is_refused_keeps_the_interrupt_and_holds_nothing() {
        McpReadBudget budget = new McpReadBudget(4 * MIB, Duration.ofSeconds(30));
        try (McpReadBudget.Lease all = budget.acquire("alice", 2 * MIB)) {
            Thread.currentThread().interrupt();
            refused(() -> budget.acquire("bob", MIB), "interrupted while waiting for the budget");
            assertThat(Thread.interrupted())
                    .as("the interrupt is not swallowed")
                    .isTrue();
        }
        try (McpReadBudget.Lease bob = budget.acquire("bob", MIB / 3)) {
            assertThat(bob)
                    .as("bob's share was given back when his wait was interrupted")
                    .isNotNull();
        }
    }
}
