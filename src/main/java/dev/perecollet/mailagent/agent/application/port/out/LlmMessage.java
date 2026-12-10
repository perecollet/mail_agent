package dev.perecollet.mailagent.agent.application.port.out;

import java.util.List;
import java.util.Objects;

/**
 * One message of the conversation sent to the model.
 *
 * <p>Tool calls only appear in assistant messages and tool results only in user messages, as the API requires.
 */
public record LlmMessage(Role role, List<ContentBlock> content) {

    public enum Role { USER, ASSISTANT }

    public LlmMessage {
        Objects.requireNonNull(role, "role");
        content = List.copyOf(Objects.requireNonNull(content, "content"));
        if (content.isEmpty()) {
            throw new IllegalArgumentException("A message needs at least one content block");
        }
        for (ContentBlock block : content) {
            if (role == Role.USER && block instanceof ContentBlock.ToolUse) {
                throw new IllegalArgumentException("Tool calls belong in assistant messages");
            }
            if (role == Role.ASSISTANT && block instanceof ContentBlock.ToolResult) {
                throw new IllegalArgumentException("Tool results belong in user messages");
            }
        }
    }

    /** A user message with a single text block. */
    public static LlmMessage user(String text) {
        return new LlmMessage(Role.USER, List.of(new ContentBlock.Text(text)));
    }

    /** An assistant message with a single text block. */
    public static LlmMessage assistant(String text) {
        return new LlmMessage(Role.ASSISTANT, List.of(new ContentBlock.Text(text)));
    }
}
