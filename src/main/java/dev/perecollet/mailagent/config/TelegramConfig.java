package dev.perecollet.mailagent.config;

import dev.perecollet.mailagent.agent.application.port.in.AskAgent;
import dev.perecollet.mailagent.telegram.adapter.in.bot.TelegramBotRunner;
import dev.perecollet.mailagent.telegram.adapter.in.bot.TelegramBotSettings;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the Telegram bot (design §9) when {@code mailagent.telegram.enabled} is true (the default). The bot only
 * reaches the agent through {@link AskAgent}. Tests turn it off, so they never call Telegram.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "mailagent.telegram", name = "enabled", havingValue = "true", matchIfMissing = true)
public class TelegramConfig {

    @Bean
    TelegramBotRunner telegramBotRunner(TelegramProperties properties, AskAgent agent) {
        return TelegramBotRunner.create(
                new TelegramBotSettings(properties.botToken(), properties.allowedChatIds()), agent);
    }
}
