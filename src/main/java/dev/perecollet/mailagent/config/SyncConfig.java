package dev.perecollet.mailagent.config;

import dev.perecollet.mailagent.sync.adapter.out.imap.AttachmentFetcher;
import dev.perecollet.mailagent.sync.adapter.out.imap.ImapSettings;
import dev.perecollet.mailagent.sync.adapter.out.metrics.MicrometerSyncMetrics;
import dev.perecollet.mailagent.sync.application.port.in.CleanupSyncRuns;
import dev.perecollet.mailagent.sync.application.port.in.GetSyncStatus;
import dev.perecollet.mailagent.sync.application.port.in.ReconcileMailbox;
import dev.perecollet.mailagent.sync.application.port.in.SyncMailbox;
import dev.perecollet.mailagent.sync.application.port.out.EmailStore;
import dev.perecollet.mailagent.sync.application.port.out.MailServerReader;
import dev.perecollet.mailagent.sync.application.port.out.SyncMetrics;
import dev.perecollet.mailagent.sync.application.port.out.SyncStateRepository;
import dev.perecollet.mailagent.sync.application.service.MailboxReconcileService;
import dev.perecollet.mailagent.sync.application.service.MailboxSyncService;
import dev.perecollet.mailagent.sync.application.service.SyncRunCleanupService;
import dev.perecollet.mailagent.sync.application.service.SyncSettings;
import dev.perecollet.mailagent.sync.application.service.SyncStatusService;
import dev.perecollet.mailagent.sync.domain.HtmlTextConverter;
import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.MailAccounts;
import dev.perecollet.mailagent.sync.domain.MessageNormalizer;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.stream.Collectors;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the sync context from {@code mailagent.*}: the configured accounts, the settings of the use cases and the
 * IMAP adapter, the message normalizer, the sync metrics (design §14), the sync, reconciliation, run-cleanup and
 * sync-status use cases and the attachment downloader the Telegram bot uses. Domain and application classes stay free of Spring; they are built
 * here.
 */
@Configuration(proxyBeanMethods = false)
public class SyncConfig {

    /** Fails startup on duplicate account ids or an invalid account. */
    @Bean
    MailAccounts mailAccounts(MailAgentProperties properties) {
        return new MailAccounts(properties.accounts().stream().map(SyncConfig::toAccount).toList());
    }

    @Bean
    SyncSettings syncSettings(MailAgentProperties properties) {
        return toSettings(properties.sync());
    }

    @Bean
    ImapSettings imapSettings(MailAgentProperties properties) {
        return new ImapSettings(properties.sync().imapTimeout());
    }

    @Bean
    MessageNormalizer messageNormalizer(
            MailAccounts mailAccounts, HtmlTextConverter htmlTextConverter, MailAgentProperties properties) {
        return new MessageNormalizer(
                mailAccounts.ownAddresses(), htmlTextConverter, properties.sync().maxBodyChars());
    }

    /** Pre-registers the per-account series of every configured account, so they exist before the first cycle. */
    @Bean
    SyncMetrics syncMetrics(MeterRegistry meterRegistry, MailAccounts mailAccounts) {
        return new MicrometerSyncMetrics(meterRegistry, mailAccounts.ids());
    }

    @Bean
    SyncMailbox syncMailbox(
            MailServerReader mailServerReader,
            EmailStore emailStore,
            SyncStateRepository syncStateRepository,
            MessageNormalizer messageNormalizer,
            SyncSettings syncSettings,
            SyncMetrics syncMetrics,
            Clock clock) {
        return new MailboxSyncService(mailServerReader, emailStore, syncStateRepository, messageNormalizer,
                syncSettings, syncMetrics, clock);
    }

    @Bean
    ReconcileMailbox reconcileMailbox(
            MailServerReader mailServerReader,
            EmailStore emailStore,
            SyncStateRepository syncStateRepository,
            SyncMetrics syncMetrics,
            Clock clock) {
        return new MailboxReconcileService(mailServerReader, emailStore, syncStateRepository, syncMetrics, clock);
    }

    /** Telegram's out port, implemented by the IMAP adapter (design §9): the only out port used across contexts. */
    @Bean
    AttachmentDownloader attachmentDownloader(MailServerReader mailServerReader, MailAccounts mailAccounts) {
        return new AttachmentFetcher(mailServerReader, mailAccounts);
    }

    @Bean
    CleanupSyncRuns cleanupSyncRuns(SyncStateRepository syncStateRepository, SyncSettings syncSettings, Clock clock) {
        return new SyncRunCleanupService(syncStateRepository, syncSettings, clock);
    }

    @Bean
    GetSyncStatus getSyncStatus(SyncStateRepository syncStateRepository, MailAgentProperties properties) {
        return new SyncStatusService(syncStateRepository, properties.accounts().stream()
                .map(MailAgentProperties.Account::id)
                .collect(Collectors.toSet()));
    }

    private static MailAccount toAccount(MailAgentProperties.Account account) {
        return new MailAccount(
                account.id(),
                account.host(),
                account.port(),
                account.ssl(),
                account.username(),
                account.password(),
                account.addresses(),
                account.folders());
    }

    private static SyncSettings toSettings(MailAgentProperties.Sync sync) {
        return new SyncSettings(
                sync.batchSize(),
                sync.initialWindow(),
                sync.maxBodyChars(),
                sync.maxAttachmentSize().toBytes(),
                sync.flagsWindow(),
                sync.runRetention());
    }
}
