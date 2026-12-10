package dev.perecollet.mailagent.agent.application.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/**
 * Settings of the agent loop (design §8), free of configuration framework types.
 *
 * @param model          model id sent to the API and used to price it
 * @param maxTokens      output token limit of each call
 * @param maxIterations  calls with tools before the last call without tools
 * @param historyTurns   previous turns of the conversation sent with each question
 * @param dailyBudgetUsd once today's spend reaches it, no API call is made
 * @param accountIds     configured account ids, listed in the system prompt
 */
public record AgentSettings(
        String model,
        int maxTokens,
        int maxIterations,
        int historyTurns,
        BigDecimal dailyBudgetUsd,
        List<String> accountIds) {

    public AgentSettings {
        Objects.requireNonNull(model, "model");
        if (model.isBlank()) {
            throw new IllegalArgumentException("model must not be blank");
        }
        if (maxTokens < 1) {
            throw new IllegalArgumentException("maxTokens must be positive: " + maxTokens);
        }
        if (maxIterations < 1) {
            throw new IllegalArgumentException("maxIterations must be positive: " + maxIterations);
        }
        if (historyTurns < 0) {
            throw new IllegalArgumentException("historyTurns must not be negative: " + historyTurns);
        }
        Objects.requireNonNull(dailyBudgetUsd, "dailyBudgetUsd");
        if (dailyBudgetUsd.signum() < 0) {
            throw new IllegalArgumentException("dailyBudgetUsd must not be negative: " + dailyBudgetUsd);
        }
        accountIds = List.copyOf(accountIds);
        if (accountIds.isEmpty()) {
            throw new IllegalArgumentException("at least one account id is required");
        }
    }
}
