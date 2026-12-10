package dev.perecollet.mailagent.agent.application.tools;

import java.util.function.Supplier;

/**
 * A tool call the model can correct: invalid arguments or an email that does not exist. The message goes back to
 * the model as an error {@code tool_result} (design §8), so it must be short, written by us and free of email
 * content or internal details.
 */
public class ToolException extends RuntimeException {

    public ToolException(String message) {
        super(message, null, false, false);
    }

    /**
     * Builds a domain value from validated arguments, turning the invariant violations of its constructor (for
     * example {@code since} after {@code until}) into a {@code ToolException}. Domain messages are written by us
     * and never contain the offending value.
     */
    static <T> T fromDomain(Supplier<T> constructor) {
        try {
            return constructor.get();
        } catch (IllegalArgumentException e) {
            throw new ToolException("Invalid arguments: " + e.getMessage() + ".");
        }
    }
}
