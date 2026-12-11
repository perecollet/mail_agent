package dev.perecollet.mailagent.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class AgentPropertiesTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class)
            .withPropertyValues(
                    "mailagent.agent.anthropic.api-key=test-key-not-real",
                    "mailagent.agent.pricing.claude-haiku-5-5.input-per-million=0.10",
                    "mailagent.agent.pricing.claude-haiku-5-5.output-per-million=0.50",
                    "mailagent.agent.pricing.claude-haiku-5-5.cache-read-per-million=0.01",
                    "mailagent.agent.pricing.claude-haiku-5-5.cache-write-per-million=0.125");

    @Test
    void defaultsMatchTheDesign() {
        contextRunner.run(context -> {
            AgentProperties agent = context.getBean(AgentProperties.class);

            assertThat(agent.model()).isEqualTo("claude-haiku-5-5");
            assertThat(agent.maxTokens()).isEqualTo(1024);
            assertThat(agent.maxIterations()).isEqualTo(6);
            assertThat(agent.historyTurns()).isEqualTo(6);
            assertThat(agent.dailyBudgetUsd()).isEqualByComparingTo("1.00");
            assertThat(agent.anthropic().baseUrl()).isEqualTo(URI.create("https://api.anthropic.com"));
            assertThat(agent.pricing()).containsKey("claude-haiku-5-5");
        });
    }

    @Test
    void failsToStartWithoutAnApiKey() {
        contextRunner.withPropertyValues("mailagent.agent.anthropic.api-key=").run(context -> assertThat(context)
                .hasFailed()
                .getFailure()
                .rootCause()
                .isInstanceOf(BindValidationException.class)
                .hasMessageContaining("apiKey"));
    }

    @Test
    void failsToStartWhenTheModelHasNoPrices() {
        contextRunner.withPropertyValues("mailagent.agent.model=claude-unpriced").run(context -> assertThat(context)
                .hasFailed()
                .getFailure()
                .rootCause()
                .isInstanceOf(BindValidationException.class)
                .hasMessageContaining("pricing must include the configured model"));
    }

    @Test
    void neverPrintsTheApiKey() {
        var anthropic = new AgentProperties.Anthropic("sk-secret", URI.create("https://api.anthropic.com"),
                Duration.ofSeconds(60), 2);
        var pricing = new AgentProperties.Pricing(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE);
        var properties = new AgentProperties("m", 1, 1, 0, BigDecimal.ONE, Map.of("m", pricing), anthropic);

        assertThat(properties.toString()).doesNotContain("sk-secret").contains("apiKey=***");
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AgentProperties.class)
    static class PropertiesConfig {
    }
}
