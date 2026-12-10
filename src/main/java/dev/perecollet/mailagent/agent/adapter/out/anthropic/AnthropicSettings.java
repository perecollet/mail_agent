package dev.perecollet.mailagent.agent.adapter.out.anthropic;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;

/**
 * Connection settings of the Anthropic adapter.
 *
 * <p>Holds the API key, so {@link #toString()} never prints it.
 *
 * @param apiKey     Anthropic API key ({@code ANTHROPIC_API_KEY})
 * @param baseUrl    API base URL; {@link #DEFAULT_BASE_URL} in production, a local stub in tests
 * @param timeout    timeout of one HTTP request
 * @param maxRetries transport retries of the SDK (429, 5xx, connection errors); each retry is billed only if the
 *                   API accepted the request
 */
public record AnthropicSettings(String apiKey, URI baseUrl, Duration timeout, int maxRetries) {

    public static final URI DEFAULT_BASE_URL = URI.create("https://api.anthropic.com");

    public AnthropicSettings {
        Objects.requireNonNull(apiKey, "apiKey");
        if (apiKey.isBlank()) {
            throw new IllegalArgumentException("apiKey must not be blank");
        }
        Objects.requireNonNull(baseUrl, "baseUrl");
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be positive: " + timeout);
        }
        if (maxRetries < 0) {
            throw new IllegalArgumentException("maxRetries must not be negative: " + maxRetries);
        }
    }

    @Override
    public String toString() {
        return "AnthropicSettings[apiKey=***, baseUrl=" + baseUrl + ", timeout=" + timeout
                + ", maxRetries=" + maxRetries + "]";
    }
}
