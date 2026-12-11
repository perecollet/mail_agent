package dev.perecollet.mailagent.agent.application.service;

import dev.perecollet.mailagent.agent.application.port.in.ResetConversation;
import dev.perecollet.mailagent.agent.application.port.out.ConversationRepository;
import java.time.Clock;
import java.util.Objects;

/** Closes the open conversation of a chat, so the next question opens a new one (design §6, §9). */
public class ConversationResetService implements ResetConversation {

    private final ConversationRepository conversations;
    private final Clock clock;

    public ConversationResetService(ConversationRepository conversations, Clock clock) {
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public boolean reset(long chatId) {
        return conversations.findOpen(chatId)
                .map(open -> {
                    conversations.close(open.close(clock.instant()));
                    return true;
                })
                .orElse(false);
    }
}
