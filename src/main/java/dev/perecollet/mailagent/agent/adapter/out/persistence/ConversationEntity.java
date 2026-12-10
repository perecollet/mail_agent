package dev.perecollet.mailagent.agent.adapter.out.persistence;

import dev.perecollet.mailagent.agent.domain.Conversation;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** Row of {@code conversation} (V2). */
@Entity
@Table(name = "conversation")
class ConversationEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "chat_id", nullable = false, updatable = false)
    private long chatId;

    @Column(name = "started_at", nullable = false, updatable = false)
    private Instant startedAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    protected ConversationEntity() {
        // for JPA
    }

    ConversationEntity(long chatId, Instant startedAt) {
        this.chatId = chatId;
        this.startedAt = startedAt;
    }

    void close(Instant at) {
        if (closedAt != null) {
            throw new IllegalStateException("Conversation " + id + " is already closed");
        }
        this.closedAt = at;
    }

    Conversation toDomain() {
        return new Conversation(id, chatId, startedAt, closedAt);
    }
}
