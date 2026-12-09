package dev.perecollet.mailagent.config;

import dev.perecollet.mailagent.sync.adapter.out.imap.ImapSettings;
import dev.perecollet.mailagent.sync.application.service.SyncSettings;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the sync use case and its IMAP adapter from {@code mailagent.sync.*}. */
@Configuration(proxyBeanMethods = false)
public class SyncConfig {

    @Bean
    SyncSettings syncSettings(MailAgentProperties properties) {
        return toSettings(properties.sync());
    }

    @Bean
    ImapSettings imapSettings(MailAgentProperties properties) {
        return new ImapSettings(properties.sync().imapTimeout());
    }

    private static SyncSettings toSettings(MailAgentProperties.Sync sync) {
        return new SyncSettings(
                sync.batchSize(),
                sync.initialWindow(),
                sync.maxBodyChars(),
                sync.maxAttachmentSize().toBytes());
    }
}
