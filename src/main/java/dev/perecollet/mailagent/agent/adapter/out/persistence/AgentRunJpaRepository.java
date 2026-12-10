package dev.perecollet.mailagent.agent.adapter.out.persistence;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface AgentRunJpaRepository extends JpaRepository<AgentRunEntity, UUID> {

    @Query("SELECT COALESCE(SUM(r.costUsd), 0) FROM AgentRunEntity r WHERE r.startedAt >= :since")
    BigDecimal sumCostSince(@Param("since") Instant since);
}
