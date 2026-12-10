package dev.perecollet.mailagent.telegram.adapter.in.bot;

import java.util.Objects;
import java.util.Set;

/**
 * Settings of the Telegram bot (design §9).
 *
 * <p>Holds the bot token, so {@link #toString()} never prints it.
 *
 * @param botToken       token issued by @BotFather ({@code TELEGRAM_BOT_TOKEN})
 * @param allowedChatIds the only chats the bot answers; every other update is ignored
 */
public record TelegramBotSettings(String botToken, Set<Long> allowedChatIds) {

    public TelegramBotSettings {
        Objects.requireNonNull(botToken, "botToken");
        if (botToken.isBlank()) {
            throw new IllegalArgumentException("botToken must not be blank");
        }
        allowedChatIds = Set.copyOf(allowedChatIds);
        if (allowedChatIds.isEmpty()) {
            throw new IllegalArgumentException("at least one allowed chat id is required");
        }
    }

    @Override
    public String toString() {
        return "TelegramBotSettings[botToken=***, allowedChatIds=" + allowedChatIds + "]";
    }
}
