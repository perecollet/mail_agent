package dev.perecollet.mailagent.agent.adapter.out.metrics;

import dev.perecollet.mailagent.agent.application.port.out.AgentMetrics;
import dev.perecollet.mailagent.agent.domain.RunStatus;
import dev.perecollet.mailagent.agent.domain.TokenUsage;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Collection;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link AgentMetrics} on Micrometer (design §14). Tags are limited to the configured model, the run outcome, the
 * token direction and the tool name, which is taken from the closed set of registered tools: any other name the
 * model sends is tagged {@code other}, so the model cannot create series.
 *
 * <p>Costs arrive already computed by {@code CostCalculator}; this adapter holds no prices. The remaining daily
 * budget is a gauge read at scrape time from a supplier; a failure there reads as {@code NaN}.
 */
public class MicrometerAgentMetrics implements AgentMetrics {

    private static final Logger log = LoggerFactory.getLogger(MicrometerAgentMetrics.class);

    static final String REQUESTS = "mailagent.agent.requests";
    static final String TOKENS = "mailagent.agent.tokens";
    static final String COST = "mailagent.agent.cost.usd";
    static final String ITERATIONS = "mailagent.agent.iterations";
    static final String TOOL_CALLS = "mailagent.agent.tool.calls";
    static final String LLM_LATENCY = "mailagent.agent.llm.latency";
    static final String BUDGET_REMAINING = "mailagent.agent.budget.remaining.usd";

    static final String MODEL = "model";
    static final String OUTCOME = "outcome";
    static final String DIRECTION = "direction";
    static final String TOOL = "tool";
    static final String OTHER_TOOL = "other";

    static final String INPUT = "input";
    static final String OUTPUT = "output";
    static final String CACHE_READ = "cache_read";
    static final String CACHE_WRITE = "cache_write";

    private final MeterRegistry registry;
    private final Set<String> knownTools;
    private final DistributionSummary iterations;

    /**
     * @param model           the configured model, whose token, cost and latency series are registered up front
     * @param tools           the names of the registered tools; any other name is counted as {@code other}
     * @param remainingBudget today's remaining budget in USD, read at scrape time
     */
    public MicrometerAgentMetrics(MeterRegistry registry, String model, Collection<String> tools,
            Supplier<BigDecimal> remainingBudget) {
        this.registry = Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(remainingBudget, "remainingBudget");
        this.knownTools = Set.copyOf(tools);
        this.iterations = DistributionSummary.builder(ITERATIONS)
                .description("API calls made by one agent run")
                .register(registry);
        Gauge.builder(BUDGET_REMAINING, remainingBudget, MicrometerAgentMetrics::read)
                .description("Daily budget left today in USD (never negative)")
                .strongReference(true)
                .register(registry);
        for (RunStatus status : RunStatus.values()) {
            if (status.isFinished()) {
                requests(status);
            }
        }
        for (String direction : new String[] {INPUT, OUTPUT, CACHE_READ, CACHE_WRITE}) {
            tokens(model, direction);
        }
        cost(model);
        latency(model);
        for (String tool : knownTools) {
            toolCalls(tool, false);
            toolCalls(tool, true);
        }
        toolCalls(OTHER_TOOL, false);
        toolCalls(OTHER_TOOL, true);
    }

    @Override
    public void runFinished(RunStatus status, int calls) {
        requests(status).increment();
        if (calls > 0) { // a budget refusal makes no call
            iterations.record(calls);
        }
    }

    @Override
    public void tokensBilled(String model, TokenUsage usage, BigDecimal costUsd) {
        tokens(model, INPUT).increment(usage.inputTokens());
        tokens(model, OUTPUT).increment(usage.outputTokens());
        tokens(model, CACHE_READ).increment(usage.cacheReadTokens());
        tokens(model, CACHE_WRITE).increment(usage.cacheWriteTokens());
        cost(model).increment(costUsd.doubleValue());
    }

    @Override
    public void llmCall(String model, Duration duration) {
        latency(model).record(duration);
    }

    @Override
    public void toolCall(String tool, boolean error) {
        toolCalls(knownTools.contains(tool) ? tool : OTHER_TOOL, error).increment();
    }

    /** The tag value of a finished run's status. */
    static String outcome(RunStatus status) {
        return switch (status) {
            case COMPLETED -> "answered";
            case MAX_ITERATIONS -> "max_iterations";
            case BUDGET_EXCEEDED -> "budget_exceeded";
            case FAILED, RUNNING -> "error";
        };
    }

    private Counter requests(RunStatus status) {
        return Counter.builder(REQUESTS)
                .description("Questions answered by the agent, by outcome")
                .tag(OUTCOME, outcome(status))
                .register(registry);
    }

    private Counter tokens(String model, String direction) {
        return Counter.builder(TOKENS)
                .description("Tokens billed by the Claude API")
                .tags(MODEL, model, DIRECTION, direction)
                .register(registry);
    }

    private Counter cost(String model) {
        return Counter.builder(COST)
                .description("Cost of the Claude API calls in USD")
                .tag(MODEL, model)
                .register(registry);
    }

    private Timer latency(String model) {
        return Timer.builder(LLM_LATENCY)
                .description("Duration of one Claude API call, failed ones included")
                .tag(MODEL, model)
                .register(registry);
    }

    private Counter toolCalls(String tool, boolean error) {
        return Counter.builder(TOOL_CALLS)
                .description("Tool calls requested by the model, by tool and outcome")
                .tags(TOOL, tool, OUTCOME, error ? "error" : "success")
                .register(registry);
    }

    private static double read(Supplier<BigDecimal> remainingBudget) {
        try {
            return remainingBudget.get().doubleValue();
        } catch (RuntimeException e) {
            // type only: a database error may carry SQL or row content
            log.warn("Could not read the remaining daily budget: {}", e.getClass().getSimpleName());
            return Double.NaN;
        }
    }
}
