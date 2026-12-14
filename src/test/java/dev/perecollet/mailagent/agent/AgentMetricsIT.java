package dev.perecollet.mailagent.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import dev.perecollet.mailagent.TestcontainersConfiguration;
import dev.perecollet.mailagent.agent.application.port.in.AskAgent;
import dev.perecollet.mailagent.agent.application.port.out.ContentBlock;
import dev.perecollet.mailagent.agent.application.port.out.LlmClient;
import dev.perecollet.mailagent.agent.application.port.out.LlmResponse;
import dev.perecollet.mailagent.agent.application.port.out.LlmResponse.StopReason;
import dev.perecollet.mailagent.agent.domain.RunStatus;
import dev.perecollet.mailagent.agent.domain.TokenUsage;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Design §14 end to end for the agent: one question answered by a mocked {@link LlmClient} (a tool call, then the
 * answer) is scraped from {@code /actuator/prometheus} with the documented names, and the token and cost counters
 * match what {@code agent_run} stored. Neither the question nor the chat id appears in the scrape. The real Claude
 * API is never called.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {
        "mailagent.accounts[0].id=test",
        "mailagent.accounts[0].host=imap.example.invalid",
        "mailagent.accounts[0].username=user@example.invalid",
        "mailagent.accounts[0].password=not-a-secret",
        "mailagent.accounts[0].addresses=user@example.invalid",
        "mailagent.sync.enabled=false"
})
@AutoConfigureMockMvc
@AutoConfigureMetrics
class AgentMetricsIT {

    private static final long CHAT_ID = 918_273_645L;
    private static final String QUESTION = "Invented question marker about invoices";
    private static final TokenUsage TOOL_CALL_USAGE = new TokenUsage(1000, 100, 2000, 0);
    private static final TokenUsage ANSWER_USAGE = new TokenUsage(500, 50, 0, 300);

    @MockitoBean
    private LlmClient llm;

    @Autowired
    private AskAgent askAgent;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private MockMvcTester mvc;

    @Test
    void aQuestionIsScrapedWithTheDocumentedNamesAndMatchesTheStoredRun() throws Exception {
        when(llm.create(any())).thenReturn(
                new LlmResponse(StopReason.TOOL_USE, List.of(
                        new ContentBlock.ToolUse("tu_1", "search_emails", "{\"text\":\"invoice\"}"),
                        new ContentBlock.ToolUse("tu_2", "invented_tool", "{}")), TOOL_CALL_USAGE),
                new LlmResponse(StopReason.END_TURN, List.of(new ContentBlock.Text("Nothing found.")), ANSWER_USAGE));

        assertThat(askAgent.ask(CHAT_ID, QUESTION).status()).isEqualTo(RunStatus.COMPLETED);

        MvcTestResult scrape = mvc.get().uri("/actuator/prometheus").exchange();
        assertThat(scrape).hasStatus(HttpStatus.OK);
        String body = scrape.getResponse().getContentAsString();

        Map<String, Object> run = jdbc.sql("""
                SELECT input_tokens, output_tokens, cache_read_tokens, cache_write_tokens, cost_usd, iterations
                FROM agent_run""").query().singleRow();
        assertThat(value(body, "mailagent_agent_tokens_total", "direction=\"input\""))
                .isEqualTo(((Number) run.get("input_tokens")).doubleValue()).isEqualTo(1500);
        assertThat(value(body, "mailagent_agent_tokens_total", "direction=\"output\""))
                .isEqualTo(((Number) run.get("output_tokens")).doubleValue()).isEqualTo(150);
        assertThat(value(body, "mailagent_agent_tokens_total", "direction=\"cache_read\""))
                .isEqualTo(((Number) run.get("cache_read_tokens")).doubleValue()).isEqualTo(2000);
        assertThat(value(body, "mailagent_agent_tokens_total", "direction=\"cache_write\""))
                .isEqualTo(((Number) run.get("cache_write_tokens")).doubleValue()).isEqualTo(300);
        BigDecimal cost = (BigDecimal) run.get("cost_usd");
        assertThat(cost).isPositive();
        assertThat(value(body, "mailagent_agent_cost_usd_total", "model=\"claude-haiku-5-5\""))
                .isCloseTo(cost.doubleValue(), org.assertj.core.data.Offset.offset(1e-9));
        assertThat(value(body, "mailagent_agent_requests_total", "outcome=\"answered\"")).isEqualTo(1);
        assertThat(value(body, "mailagent_agent_iterations_sum", ""))
                .isEqualTo(((Number) run.get("iterations")).doubleValue()).isEqualTo(2);
        assertThat(value(body, "mailagent_agent_tool_calls_total", "tool=\"search_emails\"", "outcome=\"success\""))
                .isEqualTo(1);
        assertThat(value(body, "mailagent_agent_tool_calls_total", "tool=\"other\"", "outcome=\"error\""))
                .isEqualTo(1);
        assertThat(value(body, "mailagent_agent_llm_latency_seconds_count", "model=\"claude-haiku-5-5\""))
                .isEqualTo(2);
        assertThat(body).containsPattern("mailagent_agent_llm_latency_seconds_bucket\\{");
        assertThat(value(body, "mailagent_agent_budget_remaining_usd", ""))
                .isCloseTo(BigDecimal.ONE.subtract(cost).doubleValue(), org.assertj.core.data.Offset.offset(1e-9));

        assertThat(body).doesNotContain(QUESTION, String.valueOf(CHAT_ID), "invented_tool", "invoice");
        assertThat(body.lines().filter(line -> line.startsWith("mailagent_agent_")))
                .isNotEmpty().allMatch(line -> line.contains("application=\"mail-agent\""));
    }

    /** The value of the single sample of {@code name} whose labels contain every one of {@code labels}. */
    private static double value(String body, String name, String... labels) {
        Pattern sample = Pattern.compile("^" + Pattern.quote(name) + "\\{([^}]*)} (\\S+)$", Pattern.MULTILINE);
        Matcher matcher = sample.matcher(body);
        List<Double> values = new java.util.ArrayList<>();
        while (matcher.find()) {
            String found = matcher.group(1);
            if (java.util.Arrays.stream(labels).allMatch(found::contains)) {
                values.add(Double.parseDouble(matcher.group(2)));
            }
        }
        assertThat(values).as(name + " " + String.join(",", labels)).hasSize(1);
        return values.getFirst();
    }
}
