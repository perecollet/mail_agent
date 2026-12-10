package dev.perecollet.mailagent.architecture.fixtures.telegram;

import org.telegram.telegrambots.meta.generics.TelegramClient;

/** Violates TELEGRAM_ONLY_IN_TELEGRAM_ADAPTER: TelegramBots outside telegram.adapter. */
public class TelegramOutsideAdapter {

    private TelegramClient telegram;
}
