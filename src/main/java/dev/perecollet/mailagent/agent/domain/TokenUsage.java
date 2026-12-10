package dev.perecollet.mailagent.agent.domain;

/**
 * Tokens billed by one or more Claude API calls.
 *
 * <p>{@code inputTokens} are the uncached input tokens only: cache reads and cache writes are reported, and priced,
 * separately. Counts are {@code int}, like the {@code agent_run} token columns.
 */
public record TokenUsage(int inputTokens, int outputTokens, int cacheReadTokens, int cacheWriteTokens) {

    public static final TokenUsage ZERO = new TokenUsage(0, 0, 0, 0);

    public TokenUsage {
        if (inputTokens < 0 || outputTokens < 0 || cacheReadTokens < 0 || cacheWriteTokens < 0) {
            throw new IllegalArgumentException("Token counts must not be negative");
        }
    }

    /** Sum of both usages, e.g. to accumulate the iterations of a run. */
    public TokenUsage plus(TokenUsage other) {
        return new TokenUsage(
                Math.addExact(inputTokens, other.inputTokens),
                Math.addExact(outputTokens, other.outputTokens),
                Math.addExact(cacheReadTokens, other.cacheReadTokens),
                Math.addExact(cacheWriteTokens, other.cacheWriteTokens));
    }
}
