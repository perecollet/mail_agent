package dev.perecollet.mailagent.sync.application.port.out;

/** A mail server operation failed. Wraps the client library's exceptions so they never reach the application. */
public class MailServerException extends RuntimeException {

    public MailServerException(String message) {
        super(message);
    }

    public MailServerException(String message, Throwable cause) {
        super(message, cause);
    }
}
