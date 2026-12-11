package dev.perecollet.mailagent.agent.application.port.out;

import dev.perecollet.mailagent.agent.domain.TokenUsage;
import java.util.Optional;

/**
 * A call to the model failed. The message never contains credentials.
 *
 * <p>When the API answered (and billed the call) but the reply could not be read, the exception carries the
 * tokens it reported, so the run and the daily budget still count them.
 */
public class LlmException extends RuntimeException {

    private final transient TokenUsage usage;

    public LlmException(String message, Throwable cause) {
        this(message, cause, null);
    }

    /** @param usage tokens billed by the failed call, or {@code null} if unknown or none */
    public LlmException(String message, Throwable cause, TokenUsage usage) {
        super(message, cause);
        this.usage = usage;
    }

    /** Tokens billed by the failed call, when the API reported them. */
    public Optional<TokenUsage> usage() {
        return Optional.ofNullable(usage);
    }
}
