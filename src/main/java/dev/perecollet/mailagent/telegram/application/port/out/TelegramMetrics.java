package dev.perecollet.mailagent.telegram.application.port.out;

/**
 * Operational metrics of the Telegram bot (design §14): one result per update, never a chat id or message text.
 * Implementations must not throw.
 */
public interface TelegramMetrics {

    /** How the bot dealt with one update. */
    enum UpdateResult {
        /** A command, a question, a button press or the "text only" reply was handled. */
        HANDLED,
        /** An allowlisted chat sent something the bot does not act on: no message, a group message, a forward. */
        IGNORED,
        /** The chat is not in the allowlist. */
        REJECTED_ALLOWLIST,
        /** Handling failed, or the agent's run failed. */
        ERROR
    }

    void updateProcessed(UpdateResult result);
}
