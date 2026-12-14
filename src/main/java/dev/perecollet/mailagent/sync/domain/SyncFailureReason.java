package dev.perecollet.mailagent.sync.domain;

/**
 * Why a sync step failed, coarse enough to be a metric tag (design §14). Decided by the IMAP adapter from the
 * library's exception types, never from a message; any failure outside the mail server (database, bug) is
 * {@link #OTHER}.
 */
public enum SyncFailureReason {
    /** The server rejected the login. */
    AUTH,
    /** A connect or read timed out. */
    TIMEOUT,
    /** The connection could not be established or was lost (refused, unknown host, TLS, dropped). */
    CONNECTION,
    /** Anything else. */
    OTHER
}
