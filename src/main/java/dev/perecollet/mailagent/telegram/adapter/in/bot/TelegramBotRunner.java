package dev.perecollet.mailagent.telegram.adapter.in.bot;

import dev.perecollet.mailagent.agent.application.port.in.AskAgent;
import dev.perecollet.mailagent.agent.application.port.in.GetSpending;
import dev.perecollet.mailagent.agent.application.port.in.ResetConversation;
import dev.perecollet.mailagent.mail.application.port.in.LocateAttachment;
import dev.perecollet.mailagent.mail.application.port.in.ViewEmail;
import dev.perecollet.mailagent.sync.application.port.in.GetSyncStatus;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader;
import dev.perecollet.mailagent.telegram.application.port.out.TelegramMetrics;
import java.time.ZoneId;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.telegram.telegrambots.client.okhttp.OkHttpTelegramClient;
import org.telegram.telegrambots.longpolling.TelegramBotsLongPollingApplication;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;

/**
 * Starts long polling for {@link MailAgentBot} when the application context is ready and stops it on shutdown.
 * Long polling needs no published port (design §10).
 *
 * <p>Built with {@link #create}, so wiring code never handles TelegramBots types.
 */
public final class TelegramBotRunner implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(TelegramBotRunner.class);

    private final String botToken;
    private final MailAgentBot bot;
    private TelegramBotsLongPollingApplication application;

    TelegramBotRunner(String botToken, MailAgentBot bot) {
        this.botToken = Objects.requireNonNull(botToken, "botToken");
        this.bot = Objects.requireNonNull(bot, "bot");
    }

    /**
     * A runner for a bot that answers the allowed chats of {@code settings}: questions through {@code agent},
     * commands through the other use cases, with dates shown in {@code zone}, and buttons with {@code viewEmail},
     * {@code locateAttachment} and {@code downloader}; every update is counted by {@code metrics}.
     */
    public static TelegramBotRunner create(TelegramBotSettings settings, AskAgent agent,
            ResetConversation resetConversation, GetSpending getSpending, GetSyncStatus getSyncStatus, ZoneId zone,
            ViewEmail viewEmail, LocateAttachment locateAttachment, AttachmentDownloader downloader,
            TelegramMetrics metrics) {
        var telegram = new OkHttpTelegramClient(settings.botToken());
        var renderer = new ReplyRenderer();
        var commands = new CommandHandler(resetConversation, getSpending, getSyncStatus, renderer, zone);
        var callbacks = new CallbackHandler(
                viewEmail, locateAttachment, downloader, telegram, renderer, settings.allowedChatIds());
        var bot = new MailAgentBot(
                agent, commands, telegram, renderer, callbacks, settings.allowedChatIds(), metrics);
        return new TelegramBotRunner(settings.botToken(), bot);
    }

    @Override
    public synchronized void start() {
        if (application != null) {
            return;
        }
        var app = new TelegramBotsLongPollingApplication();
        try {
            app.registerBot(botToken, bot);
        } catch (TelegramApiException e) {
            closeQuietly(app);
            // The exception text is not logged: it could include the request URL, which carries the token.
            throw new IllegalStateException("Could not start the Telegram bot: " + e.getClass().getSimpleName());
        }
        application = app;
        log.info("Telegram bot started (long polling)");
    }

    @Override
    public synchronized void stop() {
        if (application == null) {
            return;
        }
        closeQuietly(application);
        application = null;
        bot.close();
        log.info("Telegram bot stopped");
    }

    @Override
    public synchronized boolean isRunning() {
        return application != null;
    }

    private static void closeQuietly(TelegramBotsLongPollingApplication app) {
        try {
            app.close();
        } catch (Exception e) {
            log.warn("Error stopping Telegram long polling: {}", e.getClass().getSimpleName());
        }
    }
}
