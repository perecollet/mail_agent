package dev.perecollet.mailagent.config;

import dev.perecollet.mailagent.sync.application.service.SyncSettings;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the sync use case from {@code mailagent.sync.*}. */
@Configuration(proxyBeanMethods = false)
public class SyncConfig {

    @Bean
    SyncSettings syncSettings(MailAgentProperties properties) {
        return toSettings(properties.sync());
    }

    private static SyncSettings toSettings(MailAgentProperties.Sync sync) {
        return new SyncSettings(
                sync.batchSize(),
                sync.initialWindow(),
                sync.maxBodyChars(),
                sync.maxAttachmentSize().toBytes());
    }
}
