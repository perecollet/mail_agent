package dev.perecollet.mailagent.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The agent loop and its Claude API connection ({@code mailagent.agent.*}, design §8).
 *
 * @param model          model id sent to the API; must have prices in {@code pricing}
 * @param maxTokens      output token limit of each call
 * @param maxIterations  calls with tools before the last call without tools
 * @param historyTurns   previous turns sent with each question
 * @param dailyBudgetUsd no API call is made once today's spend reaches it
 * @param pricing        USD per million tokens, by model id
 * @param anthropic      API connection
 */
@Validated
@ConfigurationProperties("mailagent.agent")
public record AgentProperties(
        @NotBlank @DefaultValue("claude-haiku-4-5") String model,
        @DefaultValue("1024") @Min(1) @Max(64000) int maxTokens,
        @DefaultValue("6") @Min(1) @Max(20) int maxIterations,
        @DefaultValue("6") @Min(0) @Max(50) int historyTurns,
        @NotNull @DefaultValue("1.00") @DecimalMin("0") BigDecimal dailyBudgetUsd,
        @NotEmpty Map<String, @Valid @NotNull Pricing> pricing,
        @Valid @NotNull Anthropic anthropic) {

    @AssertTrue(message = "pricing must include the configured model")
    public boolean isModelPriced() {
        return model == null || pricing == null || pricing.containsKey(model);
    }

    /** Prices of one model in USD per million tokens. */
    public record Pricing(
            @NotNull @DecimalMin("0") BigDecimal inputPerMillion,
            @NotNull @DecimalMin("0") BigDecimal outputPerMillion,
            @NotNull @DecimalMin("0") BigDecimal cacheReadPerMillion,
            @NotNull @DecimalMin("0") BigDecimal cacheWritePerMillion) {
    }

    /**
     * Connection to the Claude API.
     *
     * @param apiKey     {@code ANTHROPIC_API_KEY}; never printed
     * @param baseUrl    API base URL
     * @param timeout    timeout of one HTTP request
     * @param maxRetries SDK transport retries (429, 5xx); keep them low
     */
    public record Anthropic(
            @NotBlank String apiKey,
            @NotNull @DefaultValue("https://api.anthropic.com") URI baseUrl,
            @NotNull @DefaultValue("PT60S") Duration timeout,
            @DefaultValue("2") @Min(0) @Max(5) int maxRetries) {

        @AssertTrue(message = "timeout must be positive")
        public boolean isTimeoutPositive() {
            return timeout == null || (!timeout.isZero() && !timeout.isNegative());
        }

        /** Never print the API key: these records end up in logs and startup failure reports. */
        @Override
        public String toString() {
            return "Anthropic[apiKey=***, baseUrl=%s, timeout=%s, maxRetries=%d]"
                    .formatted(baseUrl, timeout, maxRetries);
        }
    }
}
