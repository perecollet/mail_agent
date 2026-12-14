package dev.perecollet.mailagent.agent.adapter.out.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import dev.perecollet.mailagent.agent.domain.RunStatus;
import dev.perecollet.mailagent.agent.domain.TokenUsage;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class MicrometerAgentMetricsTest {

    private static final String MODEL = "test-model";
    private static final List<String> TOOLS = List.of("search_emails", "get_email");

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AtomicReference<Supplier<BigDecimal>> budget =
            new AtomicReference<>(() -> new BigDecimal("0.75"));
    private final MicrometerAgentMetrics metrics =
            new MicrometerAgentMetrics(registry, MODEL, TOOLS, () -> budget.get().get());

    private double requests(String outcome) {
        return registry.get(MicrometerAgentMetrics.REQUESTS).tag("outcome", outcome).counter().count();
    }

    private double tokens(String direction) {
        return registry.get(MicrometerAgentMetrics.TOKENS).tags("model", MODEL, "direction", direction)
                .counter().count();
    }

    private double toolCalls(String tool, String outcome) {
        return registry.get(MicrometerAgentMetrics.TOOL_CALLS).tags("tool", tool, "outcome", outcome)
                .counter().count();
    }

    @Test
    void registersEverySeriesUpFront() {
        assertThat(registry.get(MicrometerAgentMetrics.REQUESTS).counters())
                .extracting(c -> c.getId().getTag("outcome"))
                .containsExactlyInAnyOrder("answered", "max_iterations", "budget_exceeded", "error");
        assertThat(registry.get(MicrometerAgentMetrics.TOKENS).counters())
                .extracting(c -> c.getId().getTag("direction"))
                .containsExactlyInAnyOrder("input", "output", "cache_read", "cache_write");
        assertThat(registry.get(MicrometerAgentMetrics.COST).tag("model", MODEL).counter().count()).isZero();
        assertThat(registry.get(MicrometerAgentMetrics.LLM_LATENCY).tag("model", MODEL).timer().count()).isZero();
        assertThat(registry.get(MicrometerAgentMetrics.ITERATIONS).summary().count()).isZero();
        assertThat(registry.get(MicrometerAgentMetrics.TOOL_CALLS).counters()).hasSize(6)
                .extracting(c -> c.getId().getTag("tool"))
                .containsOnly("search_emails", "get_email", "other");
    }

    @Test
    void mapsEachFinishedStatusToItsOutcome() {
        metrics.runFinished(RunStatus.COMPLETED, 2);
        metrics.runFinished(RunStatus.MAX_ITERATIONS, 7);
        metrics.runFinished(RunStatus.BUDGET_EXCEEDED, 0);
        metrics.runFinished(RunStatus.FAILED, 1);
        metrics.runFinished(RunStatus.FAILED, 0);

        assertThat(requests("answered")).isEqualTo(1);
        assertThat(requests("max_iterations")).isEqualTo(1);
        assertThat(requests("budget_exceeded")).isEqualTo(1);
        assertThat(requests("error")).isEqualTo(2);
    }

    @Test
    void recordsIterationsOnlyForRunsThatCalledTheApi() {
        metrics.runFinished(RunStatus.COMPLETED, 2);
        metrics.runFinished(RunStatus.MAX_ITERATIONS, 7);
        metrics.runFinished(RunStatus.BUDGET_EXCEEDED, 0);
        metrics.runFinished(RunStatus.FAILED, 0);

        var summary = registry.get(MicrometerAgentMetrics.ITERATIONS).summary();
        assertThat(summary.count()).isEqualTo(2);
        assertThat(summary.totalAmount()).isEqualTo(9);
        assertThat(summary.max()).isEqualTo(7);
    }

    @Test
    void countsEveryTokenDirectionAndTheGivenCost() {
        metrics.tokensBilled(MODEL, new TokenUsage(1000, 500, 200, 0), new BigDecimal("0.002345"));
        metrics.tokensBilled(MODEL, new TokenUsage(10, 5, 0, 300), new BigDecimal("0.000100"));

        assertThat(tokens("input")).isEqualTo(1010);
        assertThat(tokens("output")).isEqualTo(505);
        assertThat(tokens("cache_read")).isEqualTo(200);
        assertThat(tokens("cache_write")).isEqualTo(300);
        assertThat(registry.get(MicrometerAgentMetrics.COST).tag("model", MODEL).counter().count())
                .isCloseTo(0.002445, org.assertj.core.data.Offset.offset(1e-12));
    }

    @Test
    void timesApiCalls() {
        metrics.llmCall(MODEL, Duration.ofMillis(1500));

        var timer = registry.get(MicrometerAgentMetrics.LLM_LATENCY).tag("model", MODEL).timer();
        assertThat(timer.count()).isEqualTo(1);
        assertThat(timer.totalTime(TimeUnit.MILLISECONDS)).isEqualTo(1500);
    }

    @Test
    void countsToolCallsByOutcomeAndBoundsUnknownNamesToOther() {
        metrics.toolCall("search_emails", false);
        metrics.toolCall("search_emails", true);
        metrics.toolCall("get_email", false);
        metrics.toolCall("delete_everything", true);
        metrics.toolCall("owner@example.com", false);

        assertThat(toolCalls("search_emails", "success")).isEqualTo(1);
        assertThat(toolCalls("search_emails", "error")).isEqualTo(1);
        assertThat(toolCalls("get_email", "success")).isEqualTo(1);
        assertThat(toolCalls("other", "error")).isEqualTo(1);
        assertThat(toolCalls("other", "success")).isEqualTo(1);
        assertThat(registry.get(MicrometerAgentMetrics.TOOL_CALLS).counters()).as("no new series").hasSize(6);
    }

    @Test
    void readsTheRemainingBudgetAtScrapeTimeAndNaNWhenItFails() {
        var gauge = registry.get(MicrometerAgentMetrics.BUDGET_REMAINING).gauge();
        assertThat(gauge.value()).isEqualTo(0.75);

        budget.set(() -> BigDecimal.ZERO);
        assertThat(gauge.value()).isZero();

        budget.set(() -> {
            throw new IllegalStateException("database down");
        });
        assertThat(gauge.value()).isNaN();
    }

    @Test
    void usesOnlyTheAllowedTags() {
        metrics.runFinished(RunStatus.COMPLETED, 1);
        metrics.tokensBilled(MODEL, new TokenUsage(1, 1, 1, 1), BigDecimal.ONE);
        metrics.llmCall(MODEL, Duration.ofMillis(1));
        metrics.toolCall("anything", false);

        assertThat(registry.getMeters().stream()
                .flatMap(meter -> meter.getId().getTags().stream())
                .map(Tag::getKey))
                .containsOnly("model", "outcome", "direction", "tool");
    }
}
