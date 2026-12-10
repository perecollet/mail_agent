package dev.perecollet.mailagent.agent.adapter.out.anthropic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anthropic.core.ObjectMappers;
import com.anthropic.models.messages.Message;
import com.fasterxml.jackson.databind.JsonNode;
import dev.perecollet.mailagent.agent.application.port.out.ContentBlock;
import dev.perecollet.mailagent.agent.application.port.out.LlmMessage;
import dev.perecollet.mailagent.agent.application.port.out.LlmRequest;
import dev.perecollet.mailagent.agent.application.port.out.LlmResponse;
import dev.perecollet.mailagent.agent.application.port.out.ToolDefinition;
import dev.perecollet.mailagent.agent.domain.TokenUsage;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Mapping between port types and SDK types, checked on the JSON the SDK would send; no HTTP. */
class AnthropicMapperTest {

    static final String SEARCH_SCHEMA = """
            {"type":"object","properties":{"text":{"type":"string"},"limit":{"type":"integer","minimum":1}},\
            "required":["text"],"additionalProperties":false}""";
    static final String GET_SCHEMA = """
            {"type":"object","properties":{"id":{"type":"integer"}},"required":["id"]}""";

    static LlmRequest toolLoopRequest() {
        return new LlmRequest("claude-haiku-4-5", 1024, "You answer questions about the user's email.",
                List.of(
                        LlmMessage.user("Any invoices this week?"),
                        new LlmMessage(LlmMessage.Role.ASSISTANT, List.of(
                                new ContentBlock.Text("Searching."),
                                new ContentBlock.ToolUse("toolu_1", "search_emails", "{\"text\":\"invoice\"}"))),
                        new LlmMessage(LlmMessage.Role.USER, List.of(
                                new ContentBlock.ToolResult("toolu_1", "{\"emails\":[]}", false)))),
                List.of(new ToolDefinition("search_emails", "Search the mailbox", SEARCH_SCHEMA),
                        new ToolDefinition("get_email", "Get one email", GET_SCHEMA)));
    }

    @Test
    void sendsModelLimitAndCachedSystemPrompt() throws Exception {
        JsonNode body = body(toolLoopRequest());

        assertThat(body.get("model").asText()).isEqualTo("claude-haiku-4-5");
        assertThat(body.get("max_tokens").asInt()).isEqualTo(1024);
        assertThat(body.get("system")).hasSize(1);
        assertThat(body.at("/system/0/text").asText()).isEqualTo("You answer questions about the user's email.");
        assertThat(body.at("/system/0/cache_control/type").asText()).isEqualTo("ephemeral");
    }

    @Test
    void serializesToolsWithTheirSchemaAndCachesOnlyTheLastOne() throws Exception {
        JsonNode tools = body(toolLoopRequest()).get("tools");

        assertThat(tools).hasSize(2);
        assertThat(tools.at("/0/name").asText()).isEqualTo("search_emails");
        assertThat(tools.at("/0/description").asText()).isEqualTo("Search the mailbox");
        assertThat(tools.at("/0/input_schema")).isEqualTo(json(SEARCH_SCHEMA));
        assertThat(tools.get(0).has("cache_control")).isFalse();
        assertThat(tools.at("/1/input_schema")).isEqualTo(json(GET_SCHEMA));
        assertThat(tools.at("/1/cache_control/type").asText()).isEqualTo("ephemeral");
    }

    @Test
    void omitsToolsWhenNoneAreOffered() throws Exception {
        LlmRequest request = new LlmRequest("claude-haiku-4-5", 1024, "system",
                List.of(LlmMessage.user("q")), List.of());

        assertThat(body(request).has("tools")).isFalse();
    }

    @Test
    void serializesToolCallsAndResults() throws Exception {
        JsonNode messages = body(toolLoopRequest()).get("messages");

        assertThat(messages).hasSize(3);
        assertThat(messages.at("/0/role").asText()).isEqualTo("user");
        assertThat(messages.at("/0/content/0/text").asText()).isEqualTo("Any invoices this week?");
        assertThat(messages.at("/1/role").asText()).isEqualTo("assistant");
        assertThat(messages.at("/1/content/0/type").asText()).isEqualTo("text");
        assertThat(messages.at("/1/content/1/type").asText()).isEqualTo("tool_use");
        assertThat(messages.at("/1/content/1/id").asText()).isEqualTo("toolu_1");
        assertThat(messages.at("/1/content/1/name").asText()).isEqualTo("search_emails");
        assertThat(messages.at("/1/content/1/input")).isEqualTo(json("{\"text\":\"invoice\"}"));
        assertThat(messages.at("/2/role").asText()).isEqualTo("user");
        assertThat(messages.at("/2/content/0/type").asText()).isEqualTo("tool_result");
        assertThat(messages.at("/2/content/0/tool_use_id").asText()).isEqualTo("toolu_1");
        assertThat(messages.at("/2/content/0/content").asText()).isEqualTo("{\"emails\":[]}");
        assertThat(messages.at("/2/content/0/is_error").asBoolean()).isFalse();
    }

    @Test
    void flagsFailedToolResults() throws Exception {
        LlmRequest request = new LlmRequest("claude-haiku-4-5", 1024, "system", List.of(
                LlmMessage.user("q"),
                new LlmMessage(LlmMessage.Role.ASSISTANT, List.of(new ContentBlock.ToolUse("t", "get_email", "{}"))),
                new LlmMessage(LlmMessage.Role.USER, List.of(new ContentBlock.ToolResult("t", "Invalid id", true)))),
                List.of());

        assertThat(body(request).at("/messages/2/content/0/is_error").asBoolean()).isTrue();
    }

    @Test
    void rejectsInvalidSchemaJson() {
        LlmRequest request = new LlmRequest("claude-haiku-4-5", 1024, "system", List.of(LlmMessage.user("q")),
                List.of(new ToolDefinition("broken", "d", "{not json")));

        assertThatThrownBy(() -> AnthropicMapper.toParams(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("broken");
    }

    @Test
    void readsToolCallsStopReasonAndUsage() throws Exception {
        Message message = message("""
                {"id":"msg_1","type":"message","role":"assistant","model":"claude-haiku-4-5-20251001",
                 "content":[{"type":"text","text":"Let me look."},
                            {"type":"tool_use","id":"toolu_9","name":"get_email","input":{"id":812}}],
                 "stop_reason":"tool_use","stop_sequence":null,
                 "usage":{"input_tokens":120,"output_tokens":45,
                          "cache_read_input_tokens":2000,"cache_creation_input_tokens":300}}""");

        LlmResponse response = AnthropicMapper.toResponse(message);

        assertThat(response.stopReason()).isEqualTo(LlmResponse.StopReason.TOOL_USE);
        assertThat(response.text()).isEqualTo("Let me look.");
        assertThat(response.toolUses()).singleElement().satisfies(toolUse -> {
            assertThat(toolUse.id()).isEqualTo("toolu_9");
            assertThat(toolUse.name()).isEqualTo("get_email");
            assertThat(json(toolUse.inputJson())).isEqualTo(json("{\"id\":812}"));
        });
        assertThat(response.usage()).isEqualTo(new TokenUsage(120, 45, 2000, 300));
    }

    @Test
    void missingCacheCountsAreZero() throws Exception {
        Message message = message("""
                {"id":"msg_2","type":"message","role":"assistant","model":"m",
                 "content":[{"type":"text","text":"Done."}],
                 "stop_reason":"end_turn","stop_sequence":null,
                 "usage":{"input_tokens":10,"output_tokens":2}}""");

        LlmResponse response = AnthropicMapper.toResponse(message);

        assertThat(response.stopReason()).isEqualTo(LlmResponse.StopReason.END_TURN);
        assertThat(response.usage()).isEqualTo(new TokenUsage(10, 2, 0, 0));
    }

    @Test
    void mapsStopReasons() throws Exception {
        assertThat(stopReason("max_tokens")).isEqualTo(LlmResponse.StopReason.MAX_TOKENS);
        assertThat(stopReason("refusal")).isEqualTo(LlmResponse.StopReason.REFUSAL);
        assertThat(stopReason("stop_sequence")).isEqualTo(LlmResponse.StopReason.OTHER);
        assertThat(stopReason("pause_turn")).isEqualTo(LlmResponse.StopReason.OTHER);
        assertThat(stopReason("a_future_reason")).isEqualTo(LlmResponse.StopReason.OTHER);
    }

    private static LlmResponse.StopReason stopReason(String reason) throws Exception {
        return AnthropicMapper.toResponse(message("""
                {"id":"m","type":"message","role":"assistant","model":"m","content":[],
                 "stop_reason":"%s","stop_sequence":null,"usage":{"input_tokens":1,"output_tokens":1}}"""
                .formatted(reason))).stopReason();
    }

    private static JsonNode body(LlmRequest request) throws Exception {
        return ObjectMappers.jsonMapper().valueToTree(AnthropicMapper.toParams(request)._body());
    }

    static JsonNode json(String json) throws Exception {
        return ObjectMappers.jsonMapper().readTree(json);
    }

    private static Message message(String json) throws Exception {
        return ObjectMappers.jsonMapper().readValue(json, Message.class);
    }
}
