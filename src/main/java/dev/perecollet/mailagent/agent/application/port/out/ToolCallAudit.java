package dev.perecollet.mailagent.agent.application.port.out;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One tool call made during a run, as stored in {@code agent_tool_call}: what the model asked for and how much it
 * got back. Used to debug and to spot odd behaviour, such as a prompt injection triggering unexpected searches.
 *
 * @param iteration the run iteration (1-based) whose response asked for the call
 * @param inputJson the tool arguments as a JSON object, as the model sent them
 * @param resultItems number of items returned, or {@code null} when the call failed or the result is not a list
 * @param resultChars length of the result sent back to the model, or {@code null} when the call failed
 * @param error a short, generic description when the call failed, otherwise {@code null}
 */
public record ToolCallAudit(
        UUID runId,
        int iteration,
        String toolName,
        String inputJson,
        Integer resultItems,
        Integer resultChars,
        Duration duration,
        String error,
        Instant createdAt) {

    public ToolCallAudit {
        Objects.requireNonNull(runId, "runId");
        if (iteration < 1) {
            throw new IllegalArgumentException("iteration must be positive: " + iteration);
        }
        Objects.requireNonNull(toolName, "toolName");
        if (toolName.isBlank()) {
            throw new IllegalArgumentException("toolName must not be blank");
        }
        Objects.requireNonNull(inputJson, "inputJson");
        if (inputJson.isBlank()) {
            throw new IllegalArgumentException("inputJson must not be blank");
        }
        requireNotNegative(resultItems, "resultItems");
        requireNotNegative(resultChars, "resultChars");
        Objects.requireNonNull(duration, "duration");
        if (duration.isNegative()) {
            throw new IllegalArgumentException("duration must not be negative");
        }
        if (error != null && error.isBlank()) {
            throw new IllegalArgumentException("error must not be blank");
        }
        Objects.requireNonNull(createdAt, "createdAt");
    }

    public boolean failed() {
        return error != null;
    }

    private static void requireNotNegative(Integer value, String name) {
        if (value != null && value < 0) {
            throw new IllegalArgumentException(name + " must not be negative: " + value);
        }
    }
}
