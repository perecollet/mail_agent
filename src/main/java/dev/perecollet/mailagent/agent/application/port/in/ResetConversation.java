package dev.perecollet.mailagent.agent.application.port.in;

/** Closes the open conversation of a chat ({@code /reset}): the next question starts without history. */
public interface ResetConversation {

    /**
     * Closes the chat's open conversation, if there is one.
     *
     * @param chatId the Telegram chat (already checked against the allowlist)
     * @return {@code true} if a conversation was closed, {@code false} if none was open
     */
    boolean reset(long chatId);
}
