package dev.perecollet.mailagent.agent.application.port.out;

import dev.perecollet.mailagent.agent.domain.Conversation;
import dev.perecollet.mailagent.agent.domain.Turn;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Store of conversations and their turns (tables {@code conversation} and {@code conversation_turn}).
 *
 * <p>A chat has at most one open conversation. Turns hold only the user's text and the assistant's final answer
 * (design D8).
 */
public interface ConversationRepository {

    /** The open conversation of the chat, if any. */
    Optional<Conversation> findOpen(long chatId);

    /**
     * Opens a new conversation for the chat. The caller first closes the open one, if any: the database allows
     * only one open conversation per chat.
     */
    Conversation open(long chatId, Instant startedAt);

    /**
     * Stores the closing time of a conversation.
     *
     * @param closed a conversation already closed with {@link Conversation#close(Instant)}
     * @throws IllegalStateException if the stored conversation is already closed: a closing time is never rewritten
     */
    void close(Conversation closed);

    /** Appends turns to the conversation, in the given order. */
    void appendTurns(long conversationId, List<Turn> turns);

    /** The last {@code limit} turns of the conversation, oldest first. */
    List<Turn> recentTurns(long conversationId, int limit);
}
