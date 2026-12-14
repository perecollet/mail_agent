package dev.perecollet.mailagent.config;

import dev.perecollet.mailagent.agent.application.port.in.AskAgent;
import dev.perecollet.mailagent.agent.application.port.in.GetSpending;
import dev.perecollet.mailagent.agent.application.port.in.ResetConversation;
import dev.perecollet.mailagent.mail.application.port.in.LocateAttachment;
import dev.perecollet.mailagent.mail.application.port.in.ViewEmail;
import dev.perecollet.mailagent.sync.application.port.in.GetSyncStatus;
import dev.perecollet.mailagent.telegram.adapter.in.bot.TelegramBotRunner;
import dev.perecollet.mailagent.telegram.adapter.in.bot.TelegramBotSettings;
import dev.perecollet.mailagent.telegram.adapter.out.metrics.MicrometerTelegramMetrics;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader;
import dev.perecollet.mailagent.telegram.application.port.out.TelegramMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the Telegram bot (design §9) when {@code mailagent.telegram.enabled} is true (the default). The bot only
 * reaches the other contexts through their inbound ports: {@link AskAgent} for questions,
 * {@link ResetConversation}, {@link GetSpending} and {@link GetSyncStatus} for commands, and {@link ViewEmail} and
 * {@link LocateAttachment} for buttons, which download attachments through {@link AttachmentDownloader} without the
 * model; dates are shown in the clock's zone ({@code mailagent.timezone}). Each update is counted by
 * {@link TelegramMetrics} (design §14). Tests turn it off, so they never call Telegram.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "mailagent.telegram", name = "enabled", havingValue = "true", matchIfMissing = true)
public class TelegramConfig {

    @Bean
    TelegramBotRunner telegramBotRunner(TelegramProperties properties, AskAgent agent,
            ResetConversation resetConversation, GetSpending getSpending, GetSyncStatus getSyncStatus, Clock clock,
            ViewEmail viewEmail, LocateAttachment locateAttachment, AttachmentDownloader attachmentDownloader,
            TelegramMetrics telegramMetrics) {
        return TelegramBotRunner.create(
                new TelegramBotSettings(properties.botToken(), properties.allowedChatIds()), agent,
                resetConversation, getSpending, getSyncStatus, clock.getZone(),
                viewEmail, locateAttachment, attachmentDownloader, telegramMetrics);
    }

    @Bean
    TelegramMetrics telegramMetrics(MeterRegistry meterRegistry) {
        return new MicrometerTelegramMetrics(meterRegistry);
    }
}
