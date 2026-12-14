package dev.perecollet.mailagent.agent.application.port.out;

import dev.perecollet.mailagent.agent.domain.RunStatus;
import dev.perecollet.mailagent.agent.domain.TokenUsage;
import java.math.BigDecimal;
import java.time.Duration;

/**
 * Operational metrics of the agent loop (design §14). Arguments are the configured model, run statuses, token
 * counts, costs, durations and tool names: never a chat id, a question, an email id, tool arguments or tool
 * results, so no protected sender can be inferred from a metric. Implementations must not throw.
 */
public interface AgentMetrics {

    /**
     * One {@code ask} ended with {@code status} after {@code calls} API calls (0 when no call was made, e.g. a
     * budget refusal). Recorded exactly once per question.
     */
    void runFinished(RunStatus status, int calls);

    /** The API billed one call: its real usage and the cost {@code CostCalculator} computed for it. */
    void tokensBilled(String model, TokenUsage usage, BigDecimal costUsd);

    /** One API call took {@code duration}, whether it succeeded or failed. */
    void llmCall(String model, Duration duration);

    /** The model called {@code tool} (any name it sent) and the call ended with or without an error result. */
    void toolCall(String tool, boolean error);
}
