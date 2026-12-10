package dev.perecollet.mailagent.agent.adapter.out.persistence;

import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

interface TurnJpaRepository extends JpaRepository<TurnEntity, Long> {

    /** Newest first: ids grow with insertion order (index {@code ix_turn_conversation}). */
    List<TurnEntity> findByConversationIdOrderByIdDesc(long conversationId, Limit limit);
}
