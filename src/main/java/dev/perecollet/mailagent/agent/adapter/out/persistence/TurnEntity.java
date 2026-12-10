package dev.perecollet.mailagent.agent.adapter.out.persistence;

import dev.perecollet.mailagent.agent.domain.Turn;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * Row of {@code conversation_turn} (V2). The conversation is a plain id column: turns are only ever read by
 * conversation id, so no object navigation is needed. Turns are never updated.
 */
@Entity
@Table(name = "conversation_turn")
class TurnEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "conversation_id", nullable = false, updatable = false)
    private long conversationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, updatable = false, length = 16)
    private Turn.Role role;

    @Column(name = "content", nullable = false, updatable = false)
    private String content;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected TurnEntity() {
        // for JPA
    }

    TurnEntity(long conversationId, Turn turn) {
        this.conversationId = conversationId;
        this.role = turn.role();
        this.content = turn.content();
        this.createdAt = turn.createdAt();
    }

    Turn toDomain() {
        return new Turn(role, content, createdAt);
    }
}
