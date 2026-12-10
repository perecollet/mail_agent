package dev.perecollet.mailagent.agent.application.port.in;

import dev.perecollet.mailagent.agent.domain.AgentReply;

/**
 * Answers a natural-language question about the user's email (design §8): the entry point of the agent context,
 * driven by the Telegram bot.
 */
public interface AskAgent {

    /**
     * Answers {@code question} within the open conversation of the chat, opening one if there is none.
     *
     * <p>Never throws for a failed model call, tool or store: the reply's status says how the run ended.
     *
     * @param chatId   the Telegram chat the question comes from (already checked against the allowlist)
     * @param question the user's text; must not be blank
     */
    AgentReply ask(long chatId, String question);
}
