package dev.perecollet.mailagent.agent.adapter.out.persistence;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

interface ConversationJpaRepository extends JpaRepository<ConversationEntity, Long> {

    Optional<ConversationEntity> findByChatIdAndClosedAtIsNull(long chatId);
}
