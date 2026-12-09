package dev.perecollet.mailagent.config;

import dev.perecollet.mailagent.sync.adapter.out.imap.ImapSettings;
import dev.perecollet.mailagent.sync.application.port.in.SyncMailbox;
import dev.perecollet.mailagent.sync.application.port.out.EmailStore;
import dev.perecollet.mailagent.sync.application.port.out.MailServerReader;
import dev.perecollet.mailagent.sync.application.port.out.SyncStateRepository;
import dev.perecollet.mailagent.sync.application.service.MailboxSyncService;
import dev.perecollet.mailagent.sync.application.service.SyncSettings;
import dev.perecollet.mailagent.sync.domain.HtmlTextConverter;
import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.MailAccounts;
import dev.perecollet.mailagent.sync.domain.MessageNormalizer;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the sync context from {@code mailagent.*}: the configured accounts, the settings of the use case and its
 * IMAP adapter, the message normalizer and the incremental sync use case. Domain and application classes stay free
 * of Spring; they are built here.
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

    @Bean
    SyncMailbox syncMailbox(
            MailServerReader mailServerReader,
            EmailStore emailStore,
            SyncStateRepository syncStateRepository,
            MessageNormalizer messageNormalizer,
            SyncSettings syncSettings,
            Clock clock) {
        return new MailboxSyncService(
                mailServerReader, emailStore, syncStateRepository, messageNormalizer, syncSettings, clock);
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
                sync.flagsWindow());
    }
}
