package dev.perecollet.mailagent.agent.adapter.out.persistence;

import dev.perecollet.mailagent.agent.application.port.out.ConversationRepository;
import dev.perecollet.mailagent.agent.domain.Conversation;
import dev.perecollet.mailagent.agent.domain.Turn;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** {@link ConversationRepository} over JPA (tables of {@code V2__agent.sql}). */
@Repository
public class JpaConversationRepository implements ConversationRepository {

    private final ConversationJpaRepository conversations;
    private final TurnJpaRepository turns;

    JpaConversationRepository(ConversationJpaRepository conversations, TurnJpaRepository turns) {
        this.conversations = conversations;
        this.turns = turns;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Conversation> findOpen(long chatId) {
        return conversations.findByChatIdAndClosedAtIsNull(chatId).map(ConversationEntity::toDomain);
    }

    @Override
    @Transactional
    public Conversation open(long chatId, Instant startedAt) {
        Objects.requireNonNull(startedAt, "startedAt");
        return conversations.saveAndFlush(new ConversationEntity(chatId, startedAt)).toDomain();
    }

    @Override
    @Transactional
    public void close(Conversation closed) {
        if (closed.isOpen()) {
            throw new IllegalArgumentException("Conversation " + closed.id() + " is not closed");
        }
        ConversationEntity entity = conversations.findById(closed.id())
                .orElseThrow(() -> new IllegalArgumentException("Unknown conversation " + closed.id()));
        entity.close(closed.closedAt());
    }

    @Override
    @Transactional
    public void appendTurns(long conversationId, List<Turn> newTurns) {
        turns.saveAll(newTurns.stream().map(turn -> new TurnEntity(conversationId, turn)).toList());
    }

    @Override
    @Transactional(readOnly = true)
    public List<Turn> recentTurns(long conversationId, int limit) {
        if (limit < 0) {
            throw new IllegalArgumentException("limit must not be negative: " + limit);
        }
        if (limit == 0) {
            return List.of();
        }
        return turns.findByConversationIdOrderByIdDesc(conversationId, Limit.of(limit)).reversed().stream()
                .map(TurnEntity::toDomain)
                .toList();
    }
}
