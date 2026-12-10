package dev.perecollet.mailagent.agent.application.port.out;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.perecollet.mailagent.agent.application.port.out.LlmMessage.Role;
import dev.perecollet.mailagent.agent.domain.TokenUsage;
import java.util.List;
import org.junit.jupiter.api.Test;

class LlmPortTypesTest {

    private static final ToolDefinition TOOL =
            new ToolDefinition("get_email", "Get one email", "{\"type\":\"object\"}");

    @Test
    void userMessagesCannotCarryToolCalls() {
        assertThatThrownBy(() -> new LlmMessage(Role.USER, List.of(new ContentBlock.ToolUse("t1", "x", "{}"))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void assistantMessagesCannotCarryToolResults() {
        assertThatThrownBy(() -> new LlmMessage(Role.ASSISTANT,
                List.of(new ContentBlock.ToolResult("t1", "{}", false))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void textMustNotBeBlank() {
        assertThatThrownBy(() -> new ContentBlock.Text(" ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void messagesNeedContent() {
        assertThatThrownBy(() -> new LlmMessage(Role.USER, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void requestMustStartWithAUserMessage() {
        assertThatThrownBy(() -> request(List.of(LlmMessage.assistant("hi")), 100))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> request(List.of(), 100)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void requestValidatesLimitsAndPrompt() {
        assertThatThrownBy(() -> request(List.of(LlmMessage.user("q")), 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LlmRequest("m", 10, " ", List.of(LlmMessage.user("q")), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LlmRequest(" ", 10, "s", List.of(LlmMessage.user("q")), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void requestCopiesItsLists() {
        var messages = new java.util.ArrayList<>(List.of(LlmMessage.user("q")));
        LlmRequest request = request(messages, 100);
        messages.add(LlmMessage.assistant("a"));

        assertThat(request.messages()).hasSize(1);
        assertThatThrownBy(() -> request.tools().add(TOOL)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void toolDefinitionRejectsBlankFields() {
        assertThatThrownBy(() -> new ToolDefinition("", "d", "{}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ToolDefinition("n", "d", " ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void responseExposesTextAndToolCalls() {
        var toolUse = new ContentBlock.ToolUse("t1", "get_email", "{\"id\":1}");
        LlmResponse response = new LlmResponse(LlmResponse.StopReason.TOOL_USE,
                List.of(new ContentBlock.Text("Looking."), toolUse, new ContentBlock.Text("More.")),
                TokenUsage.ZERO);

        assertThat(response.text()).isEqualTo("Looking.\n\nMore.");
        assertThat(response.toolUses()).containsExactly(toolUse);
        assertThat(response.toAssistantMessage().role()).isEqualTo(Role.ASSISTANT);
        assertThat(response.toAssistantMessage().content()).isEqualTo(response.content());
    }

    @Test
    void responseCannotContainToolResults() {
        assertThatThrownBy(() -> new LlmResponse(LlmResponse.StopReason.END_TURN,
                List.of(new ContentBlock.ToolResult("t1", "{}", false)), TokenUsage.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static LlmRequest request(List<LlmMessage> messages, int maxTokens) {
        return new LlmRequest("claude-haiku-4-5", maxTokens, "system", messages, List.of(TOOL));
    }
}
