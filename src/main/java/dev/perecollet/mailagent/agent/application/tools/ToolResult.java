package dev.perecollet.mailagent.agent.application.tools;

import java.util.Objects;

/**
 * The content of a {@code tool_result} block (design §8).
 *
 * @param content compact JSON on success; a short generic message on error
 * @param error   whether the block is sent with {@code is_error: true}
 */
public record ToolResult(String content, boolean error) {

    public ToolResult {
        Objects.requireNonNull(content, "content");
    }

    static ToolResult success(String json) {
        return new ToolResult(json, false);
    }

    static ToolResult failure(String message) {
        return new ToolResult(message, true);
    }
}
