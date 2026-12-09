package dev.perecollet.mailagent.sync.application.service;

import dev.perecollet.mailagent.sync.application.port.in.ReconcileMailbox;
import dev.perecollet.mailagent.sync.application.port.out.EmailStore;
import dev.perecollet.mailagent.sync.application.port.out.MailServerReader;
import dev.perecollet.mailagent.sync.application.port.out.MailboxSession;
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
 */
public class MailboxReconcileService implements ReconcileMailbox {

    private static final Logger log = LoggerFactory.getLogger(MailboxReconcileService.class);
    private static final int MAX_ERROR_LENGTH = 1000;

    /** Largest fraction of the folder's message count the server's UID listing may be short of. */
    static final double MAX_LISTING_SHORTFALL = 0.05;

    private final MailServerReader mailServer;
    private final EmailStore emailStore;
    private final SyncStateRepository syncState;
    private final Clock clock;

    public MailboxReconcileService(
            MailServerReader mailServer, EmailStore emailStore, SyncStateRepository syncState, Clock clock) {
        this.mailServer = Objects.requireNonNull(mailServer, "mailServer");
        this.emailStore = Objects.requireNonNull(emailStore, "emailStore");
        this.syncState = Objects.requireNonNull(syncState, "syncState");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public List<SyncRunResult> reconcileAccount(MailAccount account) {
        List<SyncRunResult> results = new ArrayList<>();
        MailboxSession session = mailServer.open(account);
        try {
            for (FolderRef folder : session.resolveFolders(account.folders())) {
                FolderCursor cursor;
                try {
                    cursor = syncState.loadOrCreate(account.id(), folder);
                } catch (RuntimeException e) {
                    log.error("Cannot register folder {} of account {}", folder.name(), account.id(), e);
                    continue;
                }
                reconcileFolder(session, cursor).ifPresent(result -> record(result, folder, account, results));
            }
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
            return Optional.of(SyncRunResult.success(
                    cursor.folderId(), SyncKind.RECONCILE, startedAt, clock.instant(), listed, marked));
        } catch (RuntimeException e) {
            log.error("Reconciliation of {} of account {} failed", cursor.folderName(), cursor.accountId(), e);
            return Optional.of(SyncRunResult.failure(
                    cursor.folderId(), SyncKind.RECONCILE, startedAt, clock.instant(), listed, describe(e)));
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
