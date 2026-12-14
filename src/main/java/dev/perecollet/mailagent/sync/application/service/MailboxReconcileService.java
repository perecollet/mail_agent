package dev.perecollet.mailagent.sync.application.service;

import dev.perecollet.mailagent.sync.application.port.in.ReconcileMailbox;
import dev.perecollet.mailagent.sync.application.port.out.EmailStore;
import dev.perecollet.mailagent.sync.application.port.out.MailServerReader;
import dev.perecollet.mailagent.sync.application.port.out.MailboxSession;
import dev.perecollet.mailagent.sync.application.port.out.SyncMetrics;
import dev.perecollet.mailagent.sync.application.port.out.SyncStateRepository;
import dev.perecollet.mailagent.sync.domain.FolderCursor;
import dev.perecollet.mailagent.sync.domain.FolderRef;
import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.MailboxStatus;
import dev.perecollet.mailagent.sync.domain.SyncKind;
import dev.perecollet.mailagent.sync.domain.SyncRunResult;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Daily reconciliation (design §5.4): stored, non-deleted emails of the current UIDVALIDITY whose UID is no longer on
 * the server get {@code deleted_at}. Never revives rows.
 *
 * <p>A false deletion is irreversible: rows are never revived and the cursor is already past the UID, so the email
 * would never be imported again. The run therefore fails, marking nothing, when the server's listing looks
 * incomplete: empty for a non-empty folder, or more than {@value #MAX_LISTING_SHORTFALL} (as a fraction) short of the
 * folder's message count. A small shortfall, such as a message expunged between STATUS and the listing, passes.
 *
 * <p>A stored folder the server no longer lists (deleted or renamed by another client) is never visited by the loop
 * above. It is counted as missing once per run, and only after {@value #MISSES_BEFORE_DELETION} consecutive misses
 * are its live emails marked deleted. A failed, empty or incomplete folder listing (one missing a folder resolved
 * in the same run) counts nothing and marks nothing.
 *
 * <p>Every successful folder reconciliation reports the emails it marked deleted to {@link SyncMetrics}, and every
 * failed open or folder reconciliation is counted as an error (design §14).
 */
public class MailboxReconcileService implements ReconcileMailbox {

    private static final Logger log = LoggerFactory.getLogger(MailboxReconcileService.class);
    private static final int MAX_ERROR_LENGTH = 1000;

    /** Largest fraction of the folder's message count the server's UID listing may be short of. */
    static final double MAX_LISTING_SHORTFALL = 0.05;

    /** Consecutive reconciliations a stored folder must be missing from the server before its emails are deleted. */
    static final int MISSES_BEFORE_DELETION = 3;

    private final MailServerReader mailServer;
    private final EmailStore emailStore;
    private final SyncStateRepository syncState;
    private final SyncMetrics metrics;
    private final Clock clock;

    public MailboxReconcileService(
            MailServerReader mailServer,
            EmailStore emailStore,
            SyncStateRepository syncState,
            SyncMetrics metrics,
            Clock clock) {
        this.mailServer = Objects.requireNonNull(mailServer, "mailServer");
        this.emailStore = Objects.requireNonNull(emailStore, "emailStore");
        this.syncState = Objects.requireNonNull(syncState, "syncState");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public List<SyncRunResult> reconcileAccount(MailAccount account) {
        try {
            return reconcileFolders(account);
        } catch (RuntimeException e) {
            metrics.error(account.id(), FailureReasons.of(e));
            throw e;
        }
    }

    private List<SyncRunResult> reconcileFolders(MailAccount account) {
        List<SyncRunResult> results = new ArrayList<>();
        MailboxSession session = mailServer.open(account);
        try {
            List<FolderRef> resolved = session.resolveFolders(account.folders());
            for (FolderRef folder : resolved) {
                FolderCursor cursor;
                try {
                    cursor = syncState.loadOrCreate(account.id(), folder);
                } catch (RuntimeException e) {
                    log.error("Cannot register folder {} of account {}", folder.name(), account.id(), e);
                    metrics.error(account.id(), FailureReasons.of(e));
                    continue;
                }
                reconcileFolder(session, cursor).ifPresent(result -> record(result, folder, account, results));
            }
            reconcileMissingFolders(session, account, resolved, results);
        } finally {
            closeQuietly(session, account);
        }
        return results;
    }

    /** Empty when the folder is skipped: never synchronized, or its UIDVALIDITY changed (the sync handles it). */
    private Optional<SyncRunResult> reconcileFolder(MailboxSession session, FolderCursor cursor) {
        if (!cursor.isInitialized()) {
            log.info("Reconciliation of {} in account {} skipped: never synchronized",
                    cursor.folderName(), cursor.accountId());
            return Optional.empty();
        }
        Instant startedAt = clock.instant();
        int listed = 0;
        try {
            MailboxStatus status = session.status(cursor.folder());
            if (!cursor.isValidFor(status.uidValidity())) {
                log.info("Reconciliation of {} in account {} skipped: UIDVALIDITY changed",
                        cursor.folderName(), cursor.accountId());
                return Optional.empty();
            }
            long uidValidity = cursor.uidValidity();
            List<Long> serverUids = session.allUids(cursor.folder());
            listed = serverUids.size();
            if (serverUids.isEmpty() && !status.isEmpty()) {
                // Safety rule: an empty listing for a non-empty folder must never mark everything as deleted.
                throw new IllegalStateException(
                        "Server listed no UIDs for a folder with %d messages".formatted(status.messageCount()));
            }
            if (listed < status.messageCount() * (1 - MAX_LISTING_SHORTFALL)) {
                // Same reason: a truncated listing must not mark the missing part as deleted.
                throw new IllegalStateException("Server listed %d UIDs for a folder with %d messages"
                        .formatted(listed, status.messageCount()));
            }
            Set<Long> onServer = new HashSet<>(serverUids);
            List<Long> gone = emailStore.liveUids(cursor.folderId(), uidValidity).stream()
                    .filter(uid -> !onServer.contains(uid))
                    .toList();
            int marked = gone.isEmpty()
                    ? 0
                    : emailStore.markDeleted(cursor.folderId(), uidValidity, gone, clock.instant());
            log.info("Reconciled {} of account {}: {} UIDs on the server, {} marked as deleted",
                    cursor.folderName(), cursor.accountId(), listed, marked);
            metrics.reconcileDeleted(cursor.accountId(), marked);
            return Optional.of(SyncRunResult.success(
                    cursor.folderId(), SyncKind.RECONCILE, startedAt, clock.instant(), listed, marked));
        } catch (RuntimeException e) {
            log.error("Reconciliation of {} of account {} failed", cursor.folderName(), cursor.accountId(), e);
            metrics.error(cursor.accountId(), FailureReasons.of(e));
            return Optional.of(SyncRunResult.failure(
                    cursor.folderId(), SyncKind.RECONCILE, startedAt, clock.instant(), listed, describe(e)));
        }
    }

    /**
     * Counts the stored, synchronized folders the server no longer lists and, once a folder has been missing for
     * {@value #MISSES_BEFORE_DELETION} runs in a row, marks its live emails deleted. A folder listed again has its
     * misses cleared. Lists the server's folders only when there is a candidate.
     */
    private void reconcileMissingFolders(
            MailboxSession session, MailAccount account, List<FolderRef> resolved, List<SyncRunResult> results) {
        Set<String> resolvedNames = new HashSet<>();
        resolved.forEach(folder -> resolvedNames.add(folder.name()));
        List<FolderCursor> candidates;
        try {
            candidates = syncState.storedFolders(account.id()).stream()
                    .filter(FolderCursor::isInitialized)
                    .filter(cursor -> !resolvedNames.contains(cursor.folderName()))
                    .toList();
        } catch (RuntimeException e) {
            log.error("Cannot load the stored folders of account {}", account.id(), e);
            return;
        }
        if (candidates.isEmpty()) {
            return;
        }
        Set<String> onServer;
        try {
            onServer = new HashSet<>(session.folderNames());
        } catch (RuntimeException e) {
            // Safety rule: a failed listing says nothing about which folders exist.
            log.error("Cannot list the folders of account {}: no folder counted as missing", account.id(), e);
            return;
        }
        if (onServer.isEmpty() || !onServer.containsAll(resolvedNames)) {
            // Safety rule: an empty listing, or one without a folder resolved in this very run, is incomplete and
            // never evidence that a folder is gone.
            log.warn("Account {}: the server's folder listing looks incomplete, no folder counted as missing",
                    account.id());
            return;
        }
        for (FolderCursor cursor : candidates) {
            if (onServer.contains(cursor.folderName())) {
                clearMisses(cursor);
            } else {
                reconcileMissingFolder(cursor)
                        .ifPresent(result -> record(result, cursor.folder(), account, results));
            }
        }
    }

    /** Empty while the folder has missed fewer than the threshold, or when it has no live email left to mark. */
    private Optional<SyncRunResult> reconcileMissingFolder(FolderCursor cursor) {
        Instant startedAt = clock.instant();
        try {
            int misses = syncState.recordFolderMiss(cursor.folderId());
            if (misses < MISSES_BEFORE_DELETION) {
                log.warn("Folder {} of account {} is not on the server ({} of {} consecutive misses before deletion)",
                        cursor.folderName(), cursor.accountId(), misses, MISSES_BEFORE_DELETION);
                return Optional.empty();
            }
            long uidValidity = cursor.uidValidity();
            List<Long> live = emailStore.liveUids(cursor.folderId(), uidValidity);
            if (live.isEmpty()) {
                return Optional.empty();
            }
            int marked = emailStore.markDeleted(cursor.folderId(), uidValidity, live, clock.instant());
            log.warn("Folder {} of account {} missing from the server for {} reconciliations: {} marked as deleted",
                    cursor.folderName(), cursor.accountId(), misses, marked);
            metrics.reconcileDeleted(cursor.accountId(), marked);
            return Optional.of(SyncRunResult.success(
                    cursor.folderId(), SyncKind.RECONCILE, startedAt, clock.instant(), 0, marked));
        } catch (RuntimeException e) {
            log.error("Reconciliation of missing folder {} of account {} failed",
                    cursor.folderName(), cursor.accountId(), e);
            metrics.error(cursor.accountId(), FailureReasons.of(e));
            return Optional.of(SyncRunResult.failure(
                    cursor.folderId(), SyncKind.RECONCILE, startedAt, clock.instant(), 0, describe(e)));
        }
    }

    private void clearMisses(FolderCursor cursor) {
        try {
            syncState.clearFolderMisses(cursor.folderId());
        } catch (RuntimeException e) {
            log.error("Cannot clear the misses of folder {} of account {}", cursor.folderName(), cursor.accountId(), e);
        }
    }

    private void record(SyncRunResult result, FolderRef folder, MailAccount account, List<SyncRunResult> results) {
        results.add(result);
        try {
            syncState.recordRun(result);
        } catch (RuntimeException e) {
            log.error("Cannot record the {} run of {} in account {}", result.kind(), folder.name(), account.id(), e);
        }
    }

    private static void closeQuietly(MailboxSession session, MailAccount account) {
        try {
            session.close();
        } catch (RuntimeException e) {
            log.warn("Cannot close the session of account {}", account.id(), e);
        }
    }

    private static String describe(RuntimeException e) {
        String message = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
        return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
    }
}
