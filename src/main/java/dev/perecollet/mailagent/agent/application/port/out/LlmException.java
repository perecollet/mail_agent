package dev.perecollet.mailagent.agent.application.port.out;

/** A call to the model failed. The message never contains credentials. */
public class LlmException extends RuntimeException {

    public LlmException(String message, Throwable cause) {
        super(message, cause);
    }
}
