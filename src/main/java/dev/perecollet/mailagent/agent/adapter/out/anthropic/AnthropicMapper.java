package dev.perecollet.mailagent.agent.adapter.out.anthropic;

import com.anthropic.core.JsonValue;
import com.anthropic.core.ObjectMappers;
import com.anthropic.models.messages.CacheControlEphemeral;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.TextBlockParam;
import com.anthropic.models.messages.Tool;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.anthropic.models.messages.ToolUseBlockParam;
import com.anthropic.models.messages.Usage;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.json.JsonMapper;
import dev.perecollet.mailagent.agent.application.port.out.ContentBlock;
import dev.perecollet.mailagent.agent.application.port.out.LlmMessage;
import dev.perecollet.mailagent.agent.application.port.out.LlmRequest;
import dev.perecollet.mailagent.agent.application.port.out.LlmResponse;
import dev.perecollet.mailagent.agent.application.port.out.ToolDefinition;
import dev.perecollet.mailagent.agent.domain.TokenUsage;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Translates between the {@code LlmClient} port types and the Anthropic SDK types; no I/O.
 *
 * <p>Prompt caching (design §8): the system prompt and the last tool definition carry {@code cache_control}, so
 * the tools and the system prompt are cached as one prefix. A request without tools only caches the system prompt.
 */
final class AnthropicMapper {

    private static final JsonMapper JSON = ObjectMappers.jsonMapper();
    private static final CacheControlEphemeral CACHE = CacheControlEphemeral.builder().build();

    private AnthropicMapper() {
    }

    static MessageCreateParams toParams(LlmRequest request) {
        MessageCreateParams.Builder params = MessageCreateParams.builder()
                .model(request.model())
                .maxTokens(request.maxTokens())
                .systemOfTextBlockParams(List.of(TextBlockParam.builder()
                        .text(request.system())
                        .cacheControl(CACHE)
                        .build()));
        List<ToolDefinition> tools = request.tools();
        for (int i = 0; i < tools.size(); i++) {
            params.addTool(toTool(tools.get(i), i == tools.size() - 1));
        }
        params.messages(request.messages().stream().map(AnthropicMapper::toMessageParam).toList());
        return params.build();
    }

    static LlmResponse toResponse(Message message) {
        List<ContentBlock> content = new ArrayList<>();
        for (com.anthropic.models.messages.ContentBlock block : message.content()) {
            block.text().filter(text -> !text.text().isBlank())
                    .ifPresent(text -> content.add(new ContentBlock.Text(text.text())));
            block.toolUse().ifPresent(toolUse -> content.add(
                    new ContentBlock.ToolUse(toolUse.id(), toolUse.name(), writeJson(toolUse._input()))));
            // Other block kinds (thinking, server tools) are not requested by this agent and are dropped.
        }
        return new LlmResponse(toStopReason(message.stopReason()), content, toUsage(message.usage()));
    }

    static TokenUsage toUsage(Usage usage) {
        return new TokenUsage(
                Math.toIntExact(usage.inputTokens()),
                Math.toIntExact(usage.outputTokens()),
                Math.toIntExact(usage.cacheReadInputTokens().orElse(0L)),
                Math.toIntExact(usage.cacheCreationInputTokens().orElse(0L)));
    }

    static LlmResponse.StopReason toStopReason(Optional<com.anthropic.models.messages.StopReason> stopReason) {
        if (stopReason.isEmpty()) {
            return LlmResponse.StopReason.OTHER;
        }
        com.anthropic.models.messages.StopReason reason = stopReason.get();
        if (reason.equals(com.anthropic.models.messages.StopReason.END_TURN)) {
            return LlmResponse.StopReason.END_TURN;
        }
        if (reason.equals(com.anthropic.models.messages.StopReason.TOOL_USE)) {
            return LlmResponse.StopReason.TOOL_USE;
        }
        if (reason.equals(com.anthropic.models.messages.StopReason.MAX_TOKENS)) {
            return LlmResponse.StopReason.MAX_TOKENS;
        }
        if (reason.equals(com.anthropic.models.messages.StopReason.REFUSAL)) {
            return LlmResponse.StopReason.REFUSAL;
        }
        return LlmResponse.StopReason.OTHER;
    }

    private static Tool toTool(ToolDefinition definition, boolean last) {
        Tool.Builder tool = Tool.builder()
                .name(definition.name())
                .description(definition.description())
                .inputSchema(readJson(definition.inputSchemaJson(), Tool.InputSchema.class,
                        "input schema of tool " + definition.name()));
        if (last) {
            tool.cacheControl(CACHE);
        }
        return tool.build();
    }

    private static MessageParam toMessageParam(LlmMessage message) {
        List<ContentBlockParam> blocks = message.content().stream().map(AnthropicMapper::toBlockParam).toList();
        return switch (message.role()) {
            case USER -> MessageParam.ofUserOfContentBlockParams(blocks);
            case ASSISTANT -> MessageParam.ofAssistantOfContentBlockParams(blocks);
        };
    }

    private static ContentBlockParam toBlockParam(ContentBlock block) {
        return switch (block) {
            case ContentBlock.Text text -> ContentBlockParam.ofText(TextBlockParam.builder().text(text.text()).build());
            case ContentBlock.ToolUse toolUse -> ContentBlockParam.ofToolUse(ToolUseBlockParam.builder()
                    .id(toolUse.id())
                    .name(toolUse.name())
                    .input(readJson(toolUse.inputJson(), ToolUseBlockParam.Input.class,
                            "input of tool call " + toolUse.id()))
                    .build());
            case ContentBlock.ToolResult result -> ContentBlockParam.ofToolResult(ToolResultBlockParam.builder()
                    .toolUseId(result.toolUseId())
                    .content(result.content())
                    .isError(result.isError())
                    .build());
        };
    }

    private static <T> T readJson(String json, Class<T> type, String what) {
        try {
            return JSON.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid JSON in " + what, e);
        }
    }

    private static String writeJson(JsonValue value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize tool input", e);
        }
    }
}
