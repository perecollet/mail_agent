package dev.perecollet.mailagent.agent.adapter.out.persistence;

import dev.perecollet.mailagent.agent.application.port.out.RunRepository;
import dev.perecollet.mailagent.agent.application.port.out.ToolCallAudit;
import dev.perecollet.mailagent.agent.domain.AgentRun;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** {@link RunRepository} over JPA (tables of {@code V2__agent.sql}). */
@Repository
public class JpaRunRepository implements RunRepository {

    private final AgentRunJpaRepository runs;
    private final ToolCallJpaRepository toolCalls;

    JpaRunRepository(AgentRunJpaRepository runs, ToolCallJpaRepository toolCalls) {
        this.runs = runs;
        this.toolCalls = toolCalls;
    }

    @Override
    @Transactional
    public void save(AgentRun run) {
        AgentRunEntity entity = runs.findById(run.id()).orElseGet(() -> new AgentRunEntity(run.id()));
        runs.save(entity.update(run));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<AgentRun> findById(UUID id) {
        return runs.findById(id).map(AgentRunEntity::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public BigDecimal costSince(Instant since) {
        Objects.requireNonNull(since, "since");
        return runs.sumCostSince(since);
    }

    @Override
    @Transactional
    public void recordToolCall(ToolCallAudit call) {
        toolCalls.save(new ToolCallEntity(call));
    }
}
