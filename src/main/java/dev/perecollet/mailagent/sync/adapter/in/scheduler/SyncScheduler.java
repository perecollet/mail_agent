package dev.perecollet.mailagent.sync.adapter.in.scheduler;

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
 * Runs the incremental sync of every account (design §5.1). {@code fixedDelay} counts from the end of the previous
 * cycle and the scheduler has a single thread, so cycles never overlap. One failing account does not stop the
 * others. Disabled with {@code mailagent.sync.enabled=false}.
 */
@Component
@ConditionalOnProperty(prefix = "mailagent.sync", name = "enabled", havingValue = "true", matchIfMissing = true)
public class SyncScheduler {

    private static final Logger log = LoggerFactory.getLogger(SyncScheduler.class);

    private final SyncMailbox syncMailbox;
    private final MailAccounts accounts;

    public SyncScheduler(SyncMailbox syncMailbox, MailAccounts accounts) {
        this.syncMailbox = Objects.requireNonNull(syncMailbox, "syncMailbox");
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
}
