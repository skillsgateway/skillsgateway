package dev.skillsgateway.server.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.modelcontextprotocol.modern.McpException;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** Large reads share a bounded budget of file bytes in flight (GW_FACADE_0037). */
class McpReadBudgetTests {

    private static final long MIB = 1024 * 1024;

    @Test
    void reads_are_admitted_while_their_files_fit_the_budget_and_refused_once_the_wait_runs_out() {
        McpReadBudget budget = new McpReadBudget(32 * MIB, Duration.ofMillis(50));

        McpReadBudget.Lease first = budget.acquire(16 * MIB);
        McpReadBudget.Lease second = budget.acquire(16 * MIB);
        assertThatThrownBy(() -> budget.acquire(1))
                .as("the budget is spent, so even a small read waits, and past the wait is refused")
                .isInstanceOf(McpException.class)
                .satisfies(e -> assertThat(((McpException) e).error().code()).isEqualTo(-32603));

        first.close();
        try (McpReadBudget.Lease small = budget.acquire(MIB);
                McpReadBudget.Lease rest = budget.acquire(15 * MIB)) {
            assertThatThrownBy(() -> budget.acquire(1)).isInstanceOf(McpException.class);
        }
        second.close();
        try (McpReadBudget.Lease larger = budget.acquire(64 * MIB)) {
            assertThat(larger)
                    .as("a file larger than the whole budget takes all of it, not forever")
                    .isNotNull();
            assertThatThrownBy(() -> budget.acquire(0)).isInstanceOf(McpException.class);
        }
        budget.acquire(32 * MIB).close();
    }

    @Test
    void an_interrupted_wait_is_refused_and_keeps_the_interrupt() {
        McpReadBudget budget = new McpReadBudget(MIB, Duration.ofSeconds(30));
        try (McpReadBudget.Lease all = budget.acquire(MIB)) {
            Thread.currentThread().interrupt();
            assertThatThrownBy(() -> budget.acquire(1)).isInstanceOf(McpException.class);
            assertThat(Thread.interrupted())
                    .as("the interrupt is not swallowed")
                    .isTrue();
        }
    }
}
