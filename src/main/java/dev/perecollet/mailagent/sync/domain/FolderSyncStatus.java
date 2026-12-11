package dev.perecollet.mailagent.sync.domain;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Sync status of one stored folder ({@code /estado}).
 *
 * @param lastSyncedAt end of the last successful incremental pass; {@code null} if there has been none
 * @param failures     for each kind of run whose latest run failed, that run, ordered by kind; empty when the
 *                     latest run of every kind succeeded (or there is none)
 */
public record FolderSyncStatus(String accountId, String folderName, Instant lastSyncedAt, List<FailedRun> failures) {

    public FolderSyncStatus {
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(folderName, "folderName");
        failures = List.copyOf(failures);
        if (failures.stream().map(FailedRun::kind).distinct().count() != failures.size()) {
            throw new IllegalArgumentException("At most one failure per kind of run");
        }
    }

    /** The latest run of one kind, which failed. */
    public record FailedRun(SyncKind kind, Instant finishedAt, String errorMessage) {

        public FailedRun {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(finishedAt, "finishedAt");
            Objects.requireNonNull(errorMessage, "errorMessage");
            if (errorMessage.isBlank()) {
                throw new IllegalArgumentException("A failed run needs an error message");
            }
        }
    }
}
