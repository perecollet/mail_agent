package dev.perecollet.mailagent.sync.application.service;

import dev.perecollet.mailagent.sync.application.port.in.SyncMailbox;
import dev.perecollet.mailagent.sync.application.port.out.EmailStore;
import dev.perecollet.mailagent.sync.application.port.out.MailServerReader;
import dev.perecollet.mailagent.sync.application.port.out.MailboxSession;
import dev.perecollet.mailagent.sync.application.port.out.SyncMetrics;
import dev.perecollet.mailagent.sync.application.port.out.SyncStateRepository;
import dev.perecollet.mailagent.sync.domain.EmailRecord;
import dev.perecollet.mailagent.sync.domain.FlagState;
import dev.perecollet.mailagent.sync.domain.FolderCursor;
import dev.perecollet.mailagent.sync.domain.FolderRef;
import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.MailboxStatus;
import dev.perecollet.mailagent.sync.domain.MessageNormalizer;
import dev.perecollet.mailagent.sync.domain.SyncKind;
import dev.perecollet.mailagent.sync.domain.SyncRunResult;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Incremental sync (design §5.2) followed by the flags refresh (§5.3). Each batch of emails is stored together
 * with the cursor advanced past it, so a pass interrupted by a failure resumes where it stopped, and the cursor
 * never moves backwards. After a successful incremental pass of a folder, the read status of its recent emails is
 * refreshed and recorded as a separate {@code FLAGS} run.
 *
 * <p>Each account sync reports its duration and outcome to {@link SyncMetrics} (design §14): it fails when the
 * account cannot be opened or any incremental or flags run of it failed. Every failed open or folder pass is also
 * counted as an error under the reason the mail adapter classified.
 */
public class MailboxSyncService implements SyncMailbox {

    private static final Logger log = LoggerFactory.getLogger(MailboxSyncService.class);
    private static final int MAX_ERROR_LENGTH = 1000;

    private final MailServerReader mailServer;
    private final EmailStore emailStore;
    private final SyncStateRepository syncState;
    private final MessageNormalizer normalizer;
    private final SyncSettings settings;
    private final SyncMetrics metrics;
    private final Clock clock;

    public MailboxSyncService(
            MailServerReader mailServer,
            EmailStore emailStore,
            SyncStateRepository syncState,
            MessageNormalizer normalizer,
            SyncSettings settings,
            SyncMetrics metrics,
            Clock clock) {
        this.mailServer = Objects.requireNonNull(mailServer, "mailServer");
        this.emailStore = Objects.requireNonNull(emailStore, "emailStore");
        this.syncState = Objects.requireNonNull(syncState, "syncState");
        this.normalizer = Objects.requireNonNull(normalizer, "normalizer");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public List<SyncRunResult> syncAccount(MailAccount account) {
        // Elapsed time from the monotonic clock: the injected Clock may be fixed (tests) or jump (NTP).
        long start = System.nanoTime();
        boolean succeeded = false;
        try {
            AccountPass pass = syncFolders(account);
            succeeded = pass.allFoldersRegistered() && pass.results().stream().allMatch(SyncRunResult::succeeded);
            return pass.results();
        } catch (RuntimeException e) {
            metrics.error(account.id(), FailureReasons.of(e));
            throw e;
        } finally {
            metrics.accountSynced(
                    account.id(), Duration.ofNanos(System.nanoTime() - start), succeeded, clock.instant());
        }
    }

    /** The runs of one account sync, and whether every resolved folder could be registered (it has no run if not). */
    private record AccountPass(List<SyncRunResult> results, boolean allFoldersRegistered) {
    }

    private AccountPass syncFolders(MailAccount account) {
        List<SyncRunResult> results = new ArrayList<>();
        boolean allFoldersRegistered = true;
        MailboxSession session = mailServer.open(account);
        try {
            for (FolderRef folder : session.resolveFolders(account.folders())) {
                FolderCursor cursor;
                try {
                    cursor = syncState.loadOrCreate(account.id(), folder);
                } catch (RuntimeException e) {
                    log.error("Cannot register folder {} of account {}", folder.name(), account.id(), e);
                    metrics.error(account.id(), FailureReasons.of(e));
                    allFoldersRegistered = false;
                    continue;
                }
                FolderOutcome incremental = syncFolder(session, cursor);
                record(incremental.result(), folder, account, results);
                if (incremental.result().succeeded()) {
                    metrics.messagesFetched(account.id(), folder.name(), incremental.result().messagesFetched());
                    record(refreshFlags(session, incremental.cursor()), folder, account, results);
                }
            }
        } finally {
            closeQuietly(session, account);
        }
        return new AccountPass(results, allFoldersRegistered);
    }

    private void record(SyncRunResult result, FolderRef folder, MailAccount account, List<SyncRunResult> results) {
        results.add(result);
        try {
            syncState.recordRun(result);
        } catch (RuntimeException e) {
            log.error("Cannot record the {} run of {} in account {}", result.kind(), folder.name(), account.id(), e);
        }
    }

    /** The folders are already stored and recorded: a failing logout must not lose their results. */
    private static void closeQuietly(MailboxSession session, MailAccount account) {
        try {
            session.close();
        } catch (RuntimeException e) {
            log.warn("Cannot close the session of account {}", account.id(), e);
        }
    }

    /** The result of an incremental pass and the cursor it left, after any UIDVALIDITY reset. */
    private record FolderOutcome(SyncRunResult result, FolderCursor cursor) {
    }

    private FolderOutcome syncFolder(MailboxSession session, FolderCursor stored) {
        Instant startedAt = clock.instant();
        FolderPass pass = new FolderPass(session, stored);
        try {
            pass.run();
            log.info("Synced {} of account {}: {} messages fetched",
                    stored.folderName(), stored.accountId(), pass.fetched);
            return new FolderOutcome(SyncRunResult.success(
                    stored.folderId(), SyncKind.INCREMENTAL, startedAt, clock.instant(), pass.fetched, 0), pass.cursor);
        } catch (RuntimeException e) {
            log.error("Sync of {} of account {} failed after {} messages",
                    stored.folderName(), stored.accountId(), pass.fetched, e);
            metrics.error(stored.accountId(), FailureReasons.of(e));
            return new FolderOutcome(SyncRunResult.failure(
                    stored.folderId(), SyncKind.INCREMENTAL, startedAt, clock.instant(), pass.fetched, describe(e)),
                    pass.cursor);
        }
    }

    /**
     * Refreshes the read status of the folder's emails received within the flags window (design §5.3), in batches.
     * Never writes the cursor or {@code last_synced_at}. A failure only fails this {@code FLAGS} run.
     */
    private SyncRunResult refreshFlags(MailboxSession session, FolderCursor cursor) {
        Instant startedAt = clock.instant();
        int checked = 0;
        int changed = 0;
        try {
            if (!cursor.isInitialized()) {
                throw new IllegalStateException("Cursor of folder %d has no UIDVALIDITY".formatted(cursor.folderId()));
            }
            long uidValidity = cursor.uidValidity();
            List<Long> uids = emailStore.recentUids(
                    cursor.folderId(), uidValidity, startedAt.minus(settings.flagsWindow()));
            for (int from = 0; from < uids.size(); from += settings.batchSize()) {
                List<Long> batch = uids.subList(from, Math.min(from + settings.batchSize(), uids.size()));
                List<FlagState> flags = session.flags(cursor.folder(), batch);
                changed += emailStore.updateFlags(cursor.folderId(), uidValidity, flags, clock.instant());
                checked += flags.size();
            }
            log.info("Refreshed flags of {} in account {}: {} checked, {} changed",
                    cursor.folderName(), cursor.accountId(), checked, changed);
            return SyncRunResult.success(
                    cursor.folderId(), SyncKind.FLAGS, startedAt, clock.instant(), checked, changed);
        } catch (RuntimeException e) {
            log.error("Flags refresh of {} in account {} failed after {} messages",
                    cursor.folderName(), cursor.accountId(), checked, e);
            metrics.error(cursor.accountId(), FailureReasons.of(e));
            return SyncRunResult.failure(
                    cursor.folderId(), SyncKind.FLAGS, startedAt, clock.instant(), checked, describe(e));
        }
    }

    private static String describe(RuntimeException e) {
        String message = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
        return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
    }

    /** One pass over one folder; keeps the count of stored messages so a failure can report it. */
    private final class FolderPass {

        private final MailboxSession session;
        private FolderCursor cursor;
        private int fetched;

        FolderPass(MailboxSession session, FolderCursor cursor) {
            this.session = session;
            this.cursor = cursor;
        }

        void run() {
            FolderRef folder = cursor.folder();
            MailboxStatus status = session.status(folder);

            if (!cursor.isInitialized()) {
                cursor = cursor.resetTo(status.uidValidity());
                syncState.save(cursor);
            } else if (!cursor.isValidFor(status.uidValidity())) {
                log.warn("UIDVALIDITY of {} in account {} changed; importing the folder again",
                        folder.name(), cursor.accountId());
                cursor = cursor.resetTo(status.uidValidity());
                emailStore.resetFolder(cursor);
            }

            List<Long> pending = status.isEmpty() ? List.of() : pendingUids(folder);
            for (int from = 0; from < pending.size(); from += settings.batchSize()) {
                storeBatch(folder, pending.subList(from, Math.min(from + settings.batchSize(), pending.size())));
            }

            if (status.hasUidNext()) {
                FolderCursor jumped = cursor.advancedTo(status.uidNext() - 1);
                if (!jumped.equals(cursor)) {
                    cursor = jumped;
                    syncState.save(cursor);
                }
            }
        }

        private List<Long> pendingUids(FolderRef folder) {
            List<Long> found = cursor.needsInitialSync()
                    ? session.uidsSince(folder, LocalDate.now(clock).minus(settings.initialWindow()))
                    : session.uidsAfter(folder, cursor.lastUid());
            long lastUid = cursor.lastUid();
            return found.stream().filter(uid -> uid > lastUid).distinct().sorted().toList();
        }

        private void storeBatch(FolderRef folder, List<Long> uids) {
            long uidValidity = cursor.uidValidity();
            List<EmailRecord> records = session.fetch(folder, uids).stream()
                    .map(message -> normalizer.normalize(message, cursor.accountId(), cursor.folderId(), uidValidity))
                    .toList();
            FolderCursor advanced = cursor.advancedTo(uids.getLast());
            emailStore.storeBatch(records, advanced);
            cursor = advanced;
            fetched += records.size();
        }
    }
}
