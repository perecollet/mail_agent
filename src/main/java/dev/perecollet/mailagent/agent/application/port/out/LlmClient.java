package dev.perecollet.mailagent.agent.application.port.out;

/**
 * One call to a large language model (design §8).
 *
 * <p>The agent loop talks to Claude only through this port, so the loop is tested with a mock and the SDK stays in
 * {@code agent.adapter.out.anthropic}. Implementations make exactly one API call per invocation (plus the SDK's own
 * transport retries); the iteration cap, the daily budget and cost accounting belong to the caller.
 */
public interface LlmClient {

    /**
     * Sends the conversation and returns the model's reply.
     *
     * @throws LlmException if the call fails (network, API error, invalid response)
     * @throws IllegalArgumentException if a tool schema or tool-call input in the request is not valid JSON
     */
    LlmResponse create(LlmRequest request);
}
