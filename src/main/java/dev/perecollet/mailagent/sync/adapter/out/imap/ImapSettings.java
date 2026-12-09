package dev.perecollet.mailagent.sync.adapter.out.imap;

import java.time.Duration;
import java.util.Objects;

/**
 * Connection settings of the IMAP adapter.
 *
 * @param timeout connect, read and write timeout of every IMAP connection
 */
public record ImapSettings(Duration timeout) {

    public ImapSettings {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be positive: " + timeout);
        }
        if (timeout.toMillis() > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("timeout is too long: " + timeout);
        }
    }

    /** The timeout as Jakarta Mail expects it: milliseconds, as a string property. */
    String timeoutMillis() {
        return Long.toString(timeout.toMillis());
    }
}
