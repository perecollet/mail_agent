package dev.perecollet.mailagent.agent.application.port.out;

import java.util.List;
import java.util.Objects;

/**
 * Everything one model call needs.
 *
 * <p>The adapter marks the system prompt and the last tool definition for prompt caching (design §8), so both must
 * be identical from one call to the next for the cache to hit: keep volatile data out of them where possible.
 *
 * @param model     model id, e.g. {@code claude-haiku-4-5}; also the key of its price in {@code CostCalculator}
 * @param maxTokens upper bound of output tokens for this call
 * @param system    system prompt
 * @param messages  conversation so far, oldest first, starting with a user message
 * @param tools     tools offered to the model; empty for the final call without tools
 */
public record LlmRequest(String model, int maxTokens, String system, List<LlmMessage> messages,
        List<ToolDefinition> tools) {

    public LlmRequest {
        Objects.requireNonNull(model, "model");
        if (model.isBlank()) {
            throw new IllegalArgumentException("model must not be blank");
        }
        if (maxTokens <= 0) {
            throw new IllegalArgumentException("maxTokens must be positive: " + maxTokens);
        }
        Objects.requireNonNull(system, "system");
        if (system.isBlank()) {
            throw new IllegalArgumentException("system must not be blank");
        }
        messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
        if (messages.isEmpty() || messages.getFirst().role() != LlmMessage.Role.USER) {
            throw new IllegalArgumentException("The conversation must start with a user message");
        }
        tools = List.copyOf(Objects.requireNonNull(tools, "tools"));
    }
}
