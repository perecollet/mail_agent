package dev.perecollet.mailagent.agent.adapter.out.persistence;

import dev.perecollet.mailagent.agent.domain.AgentRun;
import dev.perecollet.mailagent.agent.domain.RunStatus;
import dev.perecollet.mailagent.agent.domain.TokenUsage;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.domain.Persistable;

/**
 * Row of {@code agent_run} (V2). The id is assigned by the application, so the conversation is kept as a plain id
 * column ({@code ON DELETE SET NULL} lives in the migration).
 *
 * <p>{@link Persistable}: with an assigned id Spring Data cannot tell a new row from a detached one and would
 * {@code merge} (an extra {@code SELECT}) instead of {@code persist}.
 */
@Entity
@Table(name = "agent_run")
class AgentRunEntity implements Persistable<UUID> {

    @Id
    private UUID id;

    @Column(name = "conversation_id")
    private Long conversationId;

    @Column(name = "model", nullable = false, length = 64)
    private String model;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 24)
    private RunStatus status;

    @Column(name = "iterations", nullable = false)
    private int iterations;

    @Column(name = "input_tokens", nullable = false)
    private int inputTokens;

    @Column(name = "output_tokens", nullable = false)
    private int outputTokens;

    @Column(name = "cache_read_tokens", nullable = false)
    private int cacheReadTokens;

    @Column(name = "cache_write_tokens", nullable = false)
    private int cacheWriteTokens;

    @Column(name = "cost_usd", nullable = false, precision = 10, scale = 6)
    private BigDecimal costUsd;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "error_message")
    private String errorMessage;

    @Transient
    private boolean isNew;

    protected AgentRunEntity() {
        // for JPA: loaded rows are not new
    }

    AgentRunEntity(UUID id) {
        this.id = id;
        this.isNew = true;
    }

    @Override
    public UUID getId() {
        return id;
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    @PostLoad
    @PostPersist
    void markNotNew() {
        isNew = false;
    }

    /** Copies every column from the run; the id never changes. */
    AgentRunEntity update(AgentRun run) {
        if (!id.equals(run.id())) {
            throw new IllegalArgumentException("Run " + run.id() + " does not match row " + id);
        }
        conversationId = run.conversationId();
        model = run.model();
        status = run.status();
        iterations = run.iterations();
        TokenUsage usage = run.usage();
        inputTokens = usage.inputTokens();
        outputTokens = usage.outputTokens();
        cacheReadTokens = usage.cacheReadTokens();
        cacheWriteTokens = usage.cacheWriteTokens();
        costUsd = run.costUsd();
        startedAt = run.startedAt();
        finishedAt = run.finishedAt();
        errorMessage = run.errorMessage();
        return this;
    }

    AgentRun toDomain() {
        return new AgentRun(
                id, conversationId, model, status, iterations,
                new TokenUsage(inputTokens, outputTokens, cacheReadTokens, cacheWriteTokens),
                costUsd, startedAt, finishedAt, errorMessage);
    }
}
