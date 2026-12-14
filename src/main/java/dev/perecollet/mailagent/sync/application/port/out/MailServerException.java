package dev.perecollet.mailagent.sync.application.port.out;

import dev.perecollet.mailagent.sync.domain.SyncFailureReason;
import java.util.Objects;

/**
 * A mail server operation failed. Wraps the client library's exceptions so they never reach the application. The
 * adapter classifies the failure into a {@link SyncFailureReason}, so the application can count it without knowing
 * the library.
 */
public class MailServerException extends RuntimeException {

    private final SyncFailureReason reason;

    public MailServerException(String message) {
        this(message, SyncFailureReason.OTHER);
    }

    public MailServerException(String message, Throwable cause) {
        super(message, cause);
        this.reason = SyncFailureReason.OTHER;
    }

    public MailServerException(String message, SyncFailureReason reason) {
        super(message);
        this.reason = Objects.requireNonNull(reason, "reason");
    }

    public SyncFailureReason reason() {
        return reason;
    }
}
