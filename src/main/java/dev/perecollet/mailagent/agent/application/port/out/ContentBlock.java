package dev.perecollet.mailagent.agent.application.port.out;

import java.util.Objects;

/** One block of a message: text, a tool call by the model, or the result of a tool call. */
public sealed interface ContentBlock {

    /** Plain text, from the user or the model; never blank, which the API rejects. */
    record Text(String text) implements ContentBlock {
        public Text {
            Objects.requireNonNull(text, "text");
            if (text.isBlank()) {
                throw new IllegalArgumentException("text must not be blank");
            }
        }
    }

    /**
     * A tool call requested by the model; only in assistant messages.
     *
     * @param id        id assigned by the API, echoed back in the matching {@link ToolResult}
     * @param name      tool name
     * @param inputJson tool arguments as a JSON object, as JSON text (untrusted: validate before use)
     */
    record ToolUse(String id, String name, String inputJson) implements ContentBlock {
        public ToolUse {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(inputJson, "inputJson");
        }
    }

    /**
     * The result of a {@link ToolUse}; only in user messages.
     *
     * @param toolUseId id of the tool call it answers
     * @param content   result as text (compact JSON for the mail tools, a generic message on error)
     * @param isError   whether the tool failed, so the model can correct its arguments
     */
    record ToolResult(String toolUseId, String content, boolean isError) implements ContentBlock {
        public ToolResult {
            Objects.requireNonNull(toolUseId, "toolUseId");
            Objects.requireNonNull(content, "content");
        }
    }
}
