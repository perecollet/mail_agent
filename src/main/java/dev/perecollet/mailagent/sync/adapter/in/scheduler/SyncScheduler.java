package dev.perecollet.mailagent.sync.adapter.in.scheduler;

import dev.perecollet.mailagent.sync.application.port.in.CleanupSyncRuns;
import dev.perecollet.mailagent.sync.application.port.in.ReconcileMailbox;
import dev.perecollet.mailagent.sync.application.port.in.SyncMailbox;
import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.MailAccounts;
import dev.perecollet.mailagent.sync.domain.SyncKind;
import dev.perecollet.mailagent.sync.domain.SyncRunResult;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs the sync jobs (design §5.1): the incremental sync of every account with {@code fixedDelay}, counted from the
 * end of the previous cycle, and the daily reconciliation followed by the {@code sync_run} cleanup with a cron in
 * {@code mailagent.timezone}. The scheduler has a single thread, so jobs never overlap. One failing account does not
 * stop the others. Disabled with {@code mailagent.sync.enabled=false}.
 */
@Component
@ConditionalOnProperty(prefix = "mailagent.sync", name = "enabled", havingValue = "true", matchIfMissing = true)
public class SyncScheduler {

    private static final Logger log = LoggerFactory.getLogger(SyncScheduler.class);

    private final SyncMailbox syncMailbox;
    private final ReconcileMailbox reconcileMailbox;
    private final CleanupSyncRuns cleanupSyncRuns;
    private final MailAccounts accounts;

    public SyncScheduler(
            SyncMailbox syncMailbox,
            ReconcileMailbox reconcileMailbox,
            CleanupSyncRuns cleanupSyncRuns,
            MailAccounts accounts) {
        this.syncMailbox = Objects.requireNonNull(syncMailbox, "syncMailbox");
        this.reconcileMailbox = Objects.requireNonNull(reconcileMailbox, "reconcileMailbox");
        this.cleanupSyncRuns = Objects.requireNonNull(cleanupSyncRuns, "cleanupSyncRuns");
        this.accounts = Objects.requireNonNull(accounts, "accounts");
    }

    @Scheduled(fixedDelayString = "${mailagent.sync.interval}", initialDelayString = "${mailagent.sync.initial-delay}")
    public void syncAll() {
        for (MailAccount account : accounts.all()) {
            syncOne(account);
        }
    }

    private void syncOne(MailAccount account) {
        // Log the account id only: the MailAccount record holds credentials.
        try {
            List<SyncRunResult> results = syncMailbox.syncAccount(account);
            List<SyncRunResult> incremental = results.stream()
                    .filter(result -> result.kind() == SyncKind.INCREMENTAL)
                    .toList();
            int fetched = incremental.stream().mapToInt(SyncRunResult::messagesFetched).sum();
            long failedFolders = incremental.stream().filter(result -> !result.succeeded()).count();
            long failedFlags = results.stream()
                    .filter(result -> result.kind() == SyncKind.FLAGS && !result.succeeded())
                    .count();
            if (failedFolders == 0 && failedFlags == 0) {
                log.info("Sync of account {}: {} folders, {} messages fetched",
                        account.id(), incremental.size(), fetched);
            } else {
                log.warn("Sync of account {}: {} folders, {} messages fetched, {} folders failed, "
                                + "{} flag refreshes failed",
                        account.id(), incremental.size(), fetched, failedFolders, failedFlags);
            }
        } catch (RuntimeException e) {
            log.error("Sync of account {} failed", account.id(), e);
        }
    }

    /** Reconciles every account, then deletes old runs; the cleanup runs even when reconciliation fails. */
    @Scheduled(cron = "${mailagent.sync.reconcile-cron}", zone = "${mailagent.timezone}")
    public void reconcileAll() {
        for (MailAccount account : accounts.all()) {
            reconcileOne(account);
        }
        try {
            cleanupSyncRuns.cleanup();
        } catch (RuntimeException e) {
            log.error("Cleanup of old sync runs failed", e);
        }
    }

    private void reconcileOne(MailAccount account) {
        // Log the account id only: the MailAccount record holds credentials.
        try {
            List<SyncRunResult> results = reconcileMailbox.reconcileAccount(account);
            int marked = results.stream().mapToInt(SyncRunResult::messagesUpdated).sum();
            long failed = results.stream().filter(result -> !result.succeeded()).count();
            if (failed == 0) {
                log.info("Reconciliation of account {}: {} folders, {} emails marked as deleted",
                        account.id(), results.size(), marked);
            } else {
                log.warn("Reconciliation of account {}: {} folders, {} emails marked as deleted, {} folders failed",
                        account.id(), results.size(), marked, failed);
            }
        } catch (RuntimeException e) {
            log.error("Reconciliation of account {} failed", account.id(), e);
        }
    }
}
