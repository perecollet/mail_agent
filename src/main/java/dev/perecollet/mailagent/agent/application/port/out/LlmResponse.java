package dev.perecollet.mailagent.agent.application.port.out;

import dev.perecollet.mailagent.agent.domain.TokenUsage;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * The model's reply to one call.
 *
 * @param stopReason why the model stopped
 * @param content    text and tool-call blocks, in order (other block kinds are not used by this agent)
 * @param usage      tokens billed for this call, cache reads and writes included
 */
public record LlmResponse(StopReason stopReason, List<ContentBlock> content, TokenUsage usage) {

    public enum StopReason {
        /** The model finished its answer. */
        END_TURN,
        /** The model wants to run the tool calls in {@link #content()}. */
        TOOL_USE,
        /** The answer was cut at {@code maxTokens}. */
        MAX_TOKENS,
        /** The model declined to answer. */
        REFUSAL,
        /** Any other reason (stop sequence, paused turn, context window, a reason added to the API later). */
        OTHER
    }

    public LlmResponse {
        Objects.requireNonNull(stopReason, "stopReason");
        content = List.copyOf(Objects.requireNonNull(content, "content"));
        Objects.requireNonNull(usage, "usage");
        if (content.stream().anyMatch(ContentBlock.ToolResult.class::isInstance)) {
            throw new IllegalArgumentException("A model reply cannot contain tool results");
        }
    }

    /** The text blocks joined with blank lines; empty if there are none. */
    public String text() {
        return content.stream()
                .filter(ContentBlock.Text.class::isInstance)
                .map(block -> ((ContentBlock.Text) block).text())
                .collect(Collectors.joining("\n\n"));
    }

    /** The tool calls, in order. */
    public List<ContentBlock.ToolUse> toolUses() {
        return content.stream()
                .filter(ContentBlock.ToolUse.class::isInstance)
                .map(ContentBlock.ToolUse.class::cast)
                .toList();
    }

    /** The reply as an assistant message, to append to the conversation before the tool results. */
    public LlmMessage toAssistantMessage() {
        return new LlmMessage(LlmMessage.Role.ASSISTANT, content);
    }
}
