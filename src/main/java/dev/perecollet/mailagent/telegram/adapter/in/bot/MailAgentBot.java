package dev.perecollet.mailagent.telegram.adapter.in.bot;

import dev.perecollet.mailagent.agent.application.port.in.AskAgent;
import dev.perecollet.mailagent.agent.domain.AgentReply;
import dev.perecollet.mailagent.agent.domain.RunStatus;
import dev.perecollet.mailagent.telegram.application.port.out.TelegramMetrics;
import dev.perecollet.mailagent.telegram.application.port.out.TelegramMetrics.UpdateResult;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.longpolling.util.DefaultLongPollingUpdateConsumer;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.generics.TelegramClient;

/**
 * The Telegram bot (design §9): receives updates by long polling and answers questions through {@link AskAgent}.
 *
 * <p>Only private text messages from a chat in the allowlist reach the agent. Updates from any other chat are
 * ignored silently (nothing is sent back) and logged with the chat id only; group messages and forwards are ignored
 * too. Commands are not sent to the agent: {@link CommandHandler} answers them. Button presses are not sent either:
 * {@link CallbackHandler} handles them without the model.
 *
 * <p>Updates are processed one at a time on the consumer's single thread, so a chat never has two questions running
 * at once (the agent does not serialize runs itself). Message text is never logged.
 *
 * <p>Every update is counted exactly once by {@link TelegramMetrics} with its {@link UpdateResult}; neither the chat
 * id nor the text reaches a metric.
 */
public class MailAgentBot extends DefaultLongPollingUpdateConsumer {

    private static final Logger log = LoggerFactory.getLogger(MailAgentBot.class);

    static final String TEXT_ONLY = "Solo entiendo mensajes de texto.";

    private final AskAgent agent;
    private final CommandHandler commands;
    private final TelegramClient telegram;
    private final ReplyRenderer renderer;
    private final CallbackHandler callbacks;
    private final Set<Long> allowedChatIds;
    private final TelegramMetrics metrics;

    public MailAgentBot(AskAgent agent, CommandHandler commands, TelegramClient telegram, ReplyRenderer renderer,
            CallbackHandler callbacks, Set<Long> allowedChatIds, TelegramMetrics metrics) {
        this.agent = Objects.requireNonNull(agent, "agent");
        this.commands = Objects.requireNonNull(commands, "commands");
        this.telegram = Objects.requireNonNull(telegram, "telegram");
        this.renderer = Objects.requireNonNull(renderer, "renderer");
        this.callbacks = Objects.requireNonNull(callbacks, "callbacks");
        this.allowedChatIds = Set.copyOf(allowedChatIds);
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        if (this.allowedChatIds.isEmpty()) {
            throw new IllegalArgumentException("at least one allowed chat id is required");
        }
    }

    @Override
    public void consume(Update update) {
        UpdateResult result;
        try {
            result = handle(update);
        } catch (RuntimeException e) {
            // Keep the polling thread alive; the cause may carry message content, so only its type is logged.
            log.error("Unexpected error handling update {}: {}", update.getUpdateId(), e.getClass().getName());
            result = UpdateResult.ERROR;
        }
        metrics.updateProcessed(result);
    }

    private UpdateResult handle(Update update) {
        if (update.hasCallbackQuery()) {
            return callbacks.handle(update.getCallbackQuery());
        }
        if (!update.hasMessage()) {
            log.debug("Ignored update {} without a message", update.getUpdateId());
            return UpdateResult.IGNORED;
        }
        Message message = update.getMessage();
        long chatId = message.getChatId();
        if (!allowedChatIds.contains(chatId)) {
            log.info("Ignored update {} from chat {}: not in the allowlist", update.getUpdateId(), chatId);
            return UpdateResult.REJECTED_ALLOWLIST;
        }
        boolean writtenByTheChatOwner = Boolean.TRUE.equals(message.getChat().isUserChat())
                && message.getFrom() != null && message.getFrom().getId() == chatId;
        if (!writtenByTheChatOwner || message.getForwardOrigin() != null) {
            log.info("Ignored update {}: not a private message written in the chat", update.getUpdateId());
            return UpdateResult.IGNORED;
        }
        if (!message.hasText() || message.getText().isBlank()) {
            send(renderer.plain(chatId, TEXT_ONLY));
            return UpdateResult.HANDLED;
        }
        String text = message.getText().strip();
        if (text.startsWith("/")) {
            commands.handle(chatId, text).forEach(this::send);
            return UpdateResult.HANDLED;
        }
        AgentReply reply;
        try {
            reply = agent.ask(chatId, text);
        } catch (RuntimeException e) {
            // AskAgent should not throw; if it does, the user still hears back. Only the type is logged.
            log.error("Agent failed for update {}: {}", update.getUpdateId(), e.getClass().getName());
            reply = AgentReply.failed();
        }
        renderer.render(chatId, reply).forEach(this::send);
        return reply.status() == RunStatus.FAILED ? UpdateResult.ERROR : UpdateResult.HANDLED;
    }

    private void send(SendMessage message) {
        try {
            telegram.execute(message);
        } catch (TelegramApiException e) {
            // The API error may echo the text; log only what identifies the failure.
            log.warn("Could not send a message to chat {}: {}", message.getChatId(), e.getClass().getSimpleName());
        }
    }
}
