package dev.perecollet.mailagent.agent.adapter.out.anthropic;

import static dev.perecollet.mailagent.agent.adapter.out.anthropic.AnthropicMapperTest.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import dev.perecollet.mailagent.agent.application.port.out.LlmException;
import dev.perecollet.mailagent.agent.application.port.out.LlmResponse;
import dev.perecollet.mailagent.agent.domain.TokenUsage;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * Contract test of the adapter over HTTP against a local stub of the Messages API: the real API is never called.
 */
@ExtendWith(OutputCaptureExtension.class)
class AnthropicLlmClientTest {

    private static final String API_KEY = "sk-ant-test-0000";
    private static final String REPLY = """
            {"id":"msg_1","type":"message","role":"assistant","model":"claude-haiku-4-5-20251001",
             "content":[{"type":"tool_use","id":"toolu_1","name":"search_emails","input":{"text":"invoice"}}],
             "stop_reason":"tool_use","stop_sequence":null,
             "usage":{"input_tokens":50,"output_tokens":20,"cache_read_input_tokens":1500,
                      "cache_creation_input_tokens":0}}""";

    private HttpServer server;
    private final AtomicReference<String> requestBody = new AtomicReference<>();
    private final AtomicReference<String> apiKeyHeader = new AtomicReference<>();
    private final AtomicReference<String> path = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String reply = REPLY;

    @BeforeEach
    void startStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            path.set(exchange.getRequestURI().getPath());
            var headers = exchange.getRequestHeaders();
            // The SDK sends the configured key as x-api-key or as a bearer token, depending on its version.
            String bearer = headers.getFirst("Authorization");
            apiKeyHeader.set(headers.containsKey("x-api-key") ? headers.getFirst("x-api-key")
                    : bearer == null ? null : bearer.replaceFirst("^Bearer ", ""));
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopStub() {
        server.stop(0);
    }

    @Test
    void sendsTheRequestAndReadsTheReply(CapturedOutput output) throws Exception {
        LlmResponse response = client().create(AnthropicMapperTest.toolLoopRequest());

        assertThat(path.get()).isEqualTo("/v1/messages");
        assertThat(apiKeyHeader.get()).isEqualTo(API_KEY);
        var body = json(requestBody.get());
        assertThat(body.get("model").asText()).isEqualTo("claude-haiku-4-5");
        assertThat(body.at("/system/0/cache_control/type").asText()).isEqualTo("ephemeral");
        assertThat(body.at("/tools/1/cache_control/type").asText()).isEqualTo("ephemeral");
        assertThat(body.at("/messages/2/content/0/type").asText()).isEqualTo("tool_result");

        assertThat(response.stopReason()).isEqualTo(LlmResponse.StopReason.TOOL_USE);
        assertThat(response.toolUses()).singleElement()
                .satisfies(toolUse -> assertThat(toolUse.name()).isEqualTo("search_emails"));
        assertThat(response.usage()).isEqualTo(new TokenUsage(50, 20, 1500, 0));
        assertThat(output).contains("Claude call").doesNotContain(API_KEY);
    }

    @Test
    void wrapsApiErrorsWithoutLeakingTheKey(CapturedOutput output) {
        status = 400;
        reply = """
                {"type":"error","error":{"type":"invalid_request_error","message":"max_tokens: too large"}}""";

        assertThatThrownBy(() -> client().create(AnthropicMapperTest.toolLoopRequest()))
                .isInstanceOf(LlmException.class)
                .hasMessageContaining("HTTP 400")
                .message().doesNotContain(API_KEY).doesNotContain("max_tokens: too large");
        assertThat(output).doesNotContain(API_KEY);
    }

    @Test
    void wrapsInvalidResponses() {
        reply = REPLY.replace("\"output_tokens\":20", "\"output_tokens\":9999999999");

        assertThatThrownBy(() -> client().create(AnthropicMapperTest.toolLoopRequest()))
                .isInstanceOf(LlmException.class)
                .hasMessageContaining("Invalid response")
                .satisfies(e -> assertThat(((LlmException) e).usage()).isEmpty());
    }

    @Test
    void anInvalidReplyStillReportsTheBilledUsage() {
        reply = REPLY.replaceFirst("\"content\":\\[.*?\\],", "\"content\":\"not a list\",");

        assertThatThrownBy(() -> client().create(AnthropicMapperTest.toolLoopRequest()))
                .isInstanceOf(LlmException.class)
                .hasMessageContaining("Invalid response")
                .satisfies(e -> assertThat(((LlmException) e).usage()).contains(new TokenUsage(50, 20, 1500, 0)));
    }

    private AnthropicLlmClient client() {
        URI baseUrl = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        return AnthropicLlmClient.create(new AnthropicSettings(API_KEY, baseUrl, Duration.ofSeconds(5), 0));
    }
}
