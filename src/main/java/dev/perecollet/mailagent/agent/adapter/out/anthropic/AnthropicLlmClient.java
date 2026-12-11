package dev.perecollet.mailagent.agent.adapter.out.anthropic;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.errors.AnthropicException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.models.messages.Message;
import dev.perecollet.mailagent.agent.application.port.out.LlmClient;
import dev.perecollet.mailagent.agent.application.port.out.LlmException;
import dev.perecollet.mailagent.agent.application.port.out.LlmRequest;
import dev.perecollet.mailagent.agent.application.port.out.LlmResponse;
import dev.perecollet.mailagent.agent.domain.TokenUsage;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link LlmClient} backed by the Anthropic Messages API. This package is the only code that knows the SDK.
 *
 * <p>Logs each call's model, stop reason and tokens; never the API key, prompts or email content. Owns an HTTP
 * connection pool: {@link #close()} it on shutdown.
 */
public final class AnthropicLlmClient implements LlmClient, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(AnthropicLlmClient.class);

    private final AnthropicClient client;

    AnthropicLlmClient(AnthropicClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    /** Builds a client that talks to the API with the given settings. */
    public static AnthropicLlmClient create(AnthropicSettings settings) {
        return new AnthropicLlmClient(AnthropicOkHttpClient.builder()
                .apiKey(settings.apiKey())
                .baseUrl(settings.baseUrl().toString())
                .timeout(settings.timeout())
                .maxRetries(settings.maxRetries())
                .build());
    }

    @Override
    public LlmResponse create(LlmRequest request) {
        Message message;
        try {
            message = client.messages().create(AnthropicMapper.toParams(request));
        } catch (AnthropicException e) {
            throw new LlmException("Claude API call failed: " + describe(e), e);
        }
        LlmResponse response;
        try {
            response = AnthropicMapper.toResponse(message);
        } catch (RuntimeException e) {
            throw new LlmException("Invalid response from the Claude API", e, billedUsage(message));
        }
        log.info("Claude call: model={} stop={} tokens(in={}, out={}, cacheRead={}, cacheWrite={})",
                request.model(), response.stopReason(), response.usage().inputTokens(),
                response.usage().outputTokens(), response.usage().cacheReadTokens(),
                response.usage().cacheWriteTokens());
        return response;
    }

    @Override
    public void close() {
        client.close();
    }

    /** The tokens of a reply that could not be mapped, so the billed call is still counted; null if unreadable. */
    private static TokenUsage billedUsage(Message message) {
        try {
            return AnthropicMapper.toUsage(message.usage());
        } catch (RuntimeException e) {
            log.warn("Claude call: unreadable usage in an unreadable reply; its cost is not counted");
            return null;
        }
    }

    /** HTTP status and exception type only: the API's error body may echo prompt content. */
    private static String describe(AnthropicException e) {
        if (e instanceof AnthropicServiceException service) {
            return "HTTP " + service.statusCode() + " (" + e.getClass().getSimpleName() + ")";
        }
        return e.getClass().getSimpleName();
    }
}
