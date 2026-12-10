package dev.perecollet.mailagent.agent.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One user question resolved by the tool-use loop, stored as a row of {@code agent_run}.
 *
 * <p>Immutable: every change returns a new run. Tokens and cost accumulate over all the iterations.
 *
 * @param conversationId {@code null} when the run belongs to no conversation
 * @param finishedAt {@code null} while the run is {@link RunStatus#RUNNING}
 * @param errorMessage set only when the run {@link RunStatus#FAILED}
 */
public record AgentRun(
        UUID id,
        Long conversationId,
        String model,
        RunStatus status,
        int iterations,
        TokenUsage usage,
        BigDecimal costUsd,
        Instant startedAt,
        Instant finishedAt,
        String errorMessage) {

    public AgentRun {
        Objects.requireNonNull(id, "id");
        if (conversationId != null && conversationId < 1) {
            throw new IllegalArgumentException("conversationId must be positive: " + conversationId);
        }
        Objects.requireNonNull(model, "model");
        if (model.isBlank()) {
            throw new IllegalArgumentException("model must not be blank");
        }
        Objects.requireNonNull(status, "status");
        if (iterations < 0) {
            throw new IllegalArgumentException("iterations must not be negative: " + iterations);
        }
        Objects.requireNonNull(usage, "usage");
        Objects.requireNonNull(costUsd, "costUsd");
        if (costUsd.signum() < 0) {
            throw new IllegalArgumentException("costUsd must not be negative: " + costUsd);
        }
        Objects.requireNonNull(startedAt, "startedAt");
        if (status.isFinished() != (finishedAt != null)) {
            throw new IllegalArgumentException("finishedAt must be set exactly when the run is finished");
        }
        if (finishedAt != null && finishedAt.isBefore(startedAt)) {
            throw new IllegalArgumentException("finishedAt is before startedAt");
        }
        if ((status == RunStatus.FAILED) != (errorMessage != null)) {
            throw new IllegalArgumentException("errorMessage must be set exactly when the run failed");
        }
        if (errorMessage != null && errorMessage.isBlank()) {
            throw new IllegalArgumentException("A failed run needs an error message");
        }
    }

    /** A new run with no iterations, tokens or cost yet. */
    public static AgentRun start(UUID id, Long conversationId, String model, Instant startedAt) {
        return new AgentRun(
                id, conversationId, model, RunStatus.RUNNING, 0, TokenUsage.ZERO, BigDecimal.ZERO, startedAt, null,
                null);
    }

    /** A run refused before any API call because today's spend already reached the daily budget. */
    public static AgentRun budgetExceeded(UUID id, Long conversationId, String model, Instant at) {
        return new AgentRun(
                id, conversationId, model, RunStatus.BUDGET_EXCEEDED, 0, TokenUsage.ZERO, BigDecimal.ZERO, at, at,
                null);
    }

    /** Adds one API call: one more iteration, its tokens and its cost. */
    public AgentRun withIteration(TokenUsage callUsage, BigDecimal callCost) {
        requireRunning();
        Objects.requireNonNull(callUsage, "callUsage");
        Objects.requireNonNull(callCost, "callCost");
        if (callCost.signum() < 0) {
            throw new IllegalArgumentException("callCost must not be negative: " + callCost);
        }
        return new AgentRun(
                id, conversationId, model, status, Math.addExact(iterations, 1), usage.plus(callUsage),
                costUsd.add(callCost), startedAt, null, null);
    }

    /** Ends the run with an answer: {@link RunStatus#COMPLETED} or {@link RunStatus#MAX_ITERATIONS}. */
    public AgentRun finish(RunStatus finalStatus, Instant at) {
        requireRunning();
        if (finalStatus != RunStatus.COMPLETED && finalStatus != RunStatus.MAX_ITERATIONS) {
            throw new IllegalArgumentException("A run finishes as COMPLETED or MAX_ITERATIONS, not " + finalStatus);
        }
        return new AgentRun(
                id, conversationId, model, finalStatus, iterations, usage, costUsd, startedAt, at, null);
    }

    /** Ends the run with an error, keeping the tokens and cost already spent. */
    public AgentRun fail(String message, Instant at) {
        requireRunning();
        Objects.requireNonNull(message, "message");
        return new AgentRun(
                id, conversationId, model, RunStatus.FAILED, iterations, usage, costUsd, startedAt, at, message);
    }

    private void requireRunning() {
        if (status != RunStatus.RUNNING) {
            throw new IllegalStateException("Run " + id + " is already " + status);
        }
    }
}
