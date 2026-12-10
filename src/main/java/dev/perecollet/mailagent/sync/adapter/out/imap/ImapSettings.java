package dev.perecollet.mailagent.sync.adapter.out.imap;

import java.time.Duration;
import java.util.Objects;

/**
 * Connection settings of the IMAP adapter.
 *
 * <p>Plain {@code imap} accounts ({@code ssl=false}) must upgrade the connection with STARTTLS, so the password and
 * the mail never travel in cleartext. The only way to drop that requirement is
 * {@link #withoutStartTlsForTestsOnly(Duration)}, which is package-private on purpose: it exists for GreenMail's
 * plain IMAP server in the integration tests and is not reachable from configuration.
 */
public final class ImapSettings {

    private final Duration timeout;
    private final boolean requireStartTls;

    /**
     * Production settings: STARTTLS is required on every plain {@code imap} connection.
     *
     * @param timeout connect, read and write timeout of every IMAP connection
     */
    public ImapSettings(Duration timeout) {
        this(timeout, true);
    }

    private ImapSettings(Duration timeout, boolean requireStartTls) {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be positive: " + timeout);
        }
        if (timeout.toMillis() > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("timeout is too long: " + timeout);
        }
        this.timeout = timeout;
        this.requireStartTls = requireStartTls;
    }

    /**
     * Test-only settings that allow plain {@code imap} without STARTTLS, for GreenMail's plain IMAP server.
     * Never use it in production code.
     */
    static ImapSettings withoutStartTlsForTestsOnly(Duration timeout) {
        return new ImapSettings(timeout, false);
    }

    /** Connect, read and write timeout of every IMAP connection. */
    public Duration timeout() {
        return timeout;
    }

    /** Whether plain {@code imap} connections must be upgraded with STARTTLS. */
    boolean requireStartTls() {
        return requireStartTls;
    }

    /** The timeout as Jakarta Mail expects it: milliseconds, as a string property. */
    String timeoutMillis() {
        return Long.toString(timeout.toMillis());
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ImapSettings that
                && timeout.equals(that.timeout)
                && requireStartTls == that.requireStartTls;
    }

    @Override
    public int hashCode() {
        return Objects.hash(timeout, requireStartTls);
    }

    @Override
    public String toString() {
        return "ImapSettings[timeout=" + timeout + ", requireStartTls=" + requireStartTls + "]";
    }
}
