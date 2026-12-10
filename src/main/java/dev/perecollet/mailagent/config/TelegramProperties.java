package dev.perecollet.mailagent.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The Telegram bot ({@code mailagent.telegram.*}, design §9).
 *
 * @param enabled        whether the bot polls Telegram; tests turn it off
 * @param botToken       {@code TELEGRAM_BOT_TOKEN}; never printed
 * @param allowedChatIds the only chats the bot answers
 */
@Validated
@ConfigurationProperties("mailagent.telegram")
public record TelegramProperties(
        @DefaultValue("true") boolean enabled,
        String botToken,
        @NotNull @DefaultValue Set<@NotNull Long> allowedChatIds) {

    @AssertTrue(message = "bot-token is required when the bot is enabled")
    public boolean isBotTokenPresentWhenEnabled() {
        return !enabled || (botToken != null && !botToken.isBlank());
    }

    @AssertTrue(message = "allowed-chat-ids must not be empty when the bot is enabled")
    public boolean isAllowlistPresentWhenEnabled() {
        return !enabled || (allowedChatIds != null && !allowedChatIds.isEmpty());
    }

    /** Never print the token: these records end up in logs and startup failure reports. */
    @Override
    public String toString() {
        return "TelegramProperties[enabled=%s, botToken=***, allowedChatIds=%s]".formatted(enabled, allowedChatIds);
    }
}
