package dev.perecollet.mailagent.config;

import dev.perecollet.mailagent.agent.adapter.out.anthropic.AnthropicLlmClient;
import dev.perecollet.mailagent.agent.adapter.out.anthropic.AnthropicSettings;
import dev.perecollet.mailagent.agent.adapter.out.metrics.MicrometerAgentMetrics;
import dev.perecollet.mailagent.agent.application.port.in.AskAgent;
import dev.perecollet.mailagent.agent.application.port.in.GetSpending;
import dev.perecollet.mailagent.agent.application.port.in.ResetConversation;
import dev.perecollet.mailagent.agent.application.port.out.AgentMetrics;
import dev.perecollet.mailagent.agent.application.port.out.ConversationRepository;
import dev.perecollet.mailagent.agent.application.port.out.LlmClient;
import dev.perecollet.mailagent.agent.application.port.out.RunRepository;
import dev.perecollet.mailagent.agent.application.service.AgentService;
import dev.perecollet.mailagent.agent.application.service.AgentSettings;
import dev.perecollet.mailagent.agent.application.service.ConversationResetService;
import dev.perecollet.mailagent.agent.application.service.SpendingService;
import dev.perecollet.mailagent.agent.application.tools.ToolDefinition;
import dev.perecollet.mailagent.agent.application.tools.ToolRegistry;
import dev.perecollet.mailagent.agent.domain.CostCalculator;
import dev.perecollet.mailagent.agent.domain.ModelPricing;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the agent loop (design §8): the Claude API client, prices, settings and the {@link AskAgent} use case, plus
 * the {@link ResetConversation} and {@link GetSpending} use cases behind the bot's commands, and the agent metrics
 * (design §14).
 * The {@link Clock} is in {@code mailagent.timezone}, so the daily budget restarts at local midnight.
 */
@Configuration(proxyBeanMethods = false)
public class AgentConfig {

    /** Closed on shutdown (Spring infers {@code close()}): it owns an HTTP connection pool. */
    @Bean
    AnthropicLlmClient llmClient(AgentProperties properties) {
        AgentProperties.Anthropic api = properties.anthropic();
        return AnthropicLlmClient.create(
                new AnthropicSettings(api.apiKey(), api.baseUrl(), api.timeout(), api.maxRetries()));
    }

    @Bean
    CostCalculator costCalculator(AgentProperties properties) {
        Map<String, ModelPricing> prices = new LinkedHashMap<>();
        properties.pricing().forEach((model, p) -> prices.put(model, new ModelPricing(
                p.inputPerMillion(), p.outputPerMillion(), p.cacheReadPerMillion(), p.cacheWritePerMillion())));
        return new CostCalculator(prices);
    }

    @Bean
    AgentService agentService(LlmClient llm, ToolRegistry tools, CostCalculator costs,
            ConversationRepository conversations, RunRepository runs, AgentProperties properties,
            MailAgentProperties mailAgent, AgentMetrics agentMetrics, Clock clock) {
        var settings = new AgentSettings(properties.model(), properties.maxTokens(), properties.maxIterations(),
                properties.historyTurns(), properties.dailyBudgetUsd(),
                mailAgent.accounts().stream().map(MailAgentProperties.Account::id).toList());
        return new AgentService(llm, tools, costs, conversations, runs, settings, agentMetrics, clock);
    }

    /**
     * Registers the series of the configured model and of every registered tool up front. The remaining budget is
     * read at scrape time through {@link GetSpending}, with the same day boundary as the budget check.
     */
    @Bean
    AgentMetrics agentMetrics(MeterRegistry meterRegistry, AgentProperties properties, ToolRegistry tools,
            GetSpending getSpending) {
        return new MicrometerAgentMetrics(meterRegistry, properties.model(),
                tools.definitions().stream().map(ToolDefinition::name).toList(),
                () -> getSpending.spending().remainingToday());
    }

    @Bean
    ResetConversation resetConversation(ConversationRepository conversations, Clock clock) {
        return new ConversationResetService(conversations, clock);
    }

    @Bean
    GetSpending getSpending(RunRepository runs, AgentProperties properties, Clock clock) {
        return new SpendingService(runs, properties.dailyBudgetUsd(), clock);
    }
}
