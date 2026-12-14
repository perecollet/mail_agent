package dev.perecollet.mailagent.sync.application.port.out;

import dev.perecollet.mailagent.sync.domain.SyncFailureReason;
import java.time.Duration;
import java.time.Instant;

/**
 * Operational metrics of the synchronizer (design §14). Arguments are bounded by configuration (account ids,
 * configured folders) or by enums: never an address, a subject, an email id or an exception message, so no
 * protected sender can be inferred from a metric. Implementations must not throw.
 */
public interface SyncMetrics {

    /** One full sync of one account finished; {@code finishedAt} becomes the last success when it succeeded. */
    void accountSynced(String account, Duration duration, boolean succeeded, Instant finishedAt);

    /** A successful incremental pass of one folder stored {@code count} messages (0 included). */
    void messagesFetched(String account, String folder, int count);

    /** A failed open of the account or a failed folder pass (incremental, flags or reconcile). */
    void error(String account, SyncFailureReason reason);

    /** A successful folder reconciliation marked {@code count} emails deleted (0 included). */
    void reconcileDeleted(String account, int count);
}
