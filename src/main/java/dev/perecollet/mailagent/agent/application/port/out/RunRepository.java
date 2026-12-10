package dev.perecollet.mailagent.agent.application.port.out;

import dev.perecollet.mailagent.agent.domain.AgentRun;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Store of agent runs (table {@code agent_run}) and of the audit of their tool calls ({@code agent_tool_call}). */
public interface RunRepository {

    /** Inserts the run, or updates it if a run with the same id is already stored. */
    void save(AgentRun run);

    Optional<AgentRun> findById(UUID id);

    /** Total cost of the runs started at or after {@code since}: the spend counted by the daily budget. */
    BigDecimal costSince(Instant since);

    /** Appends one tool call to the audit of its run, which must already be stored. */
    void recordToolCall(ToolCallAudit call);
}
