package dev.perecollet.mailagent.agent.adapter.out.persistence;

import dev.perecollet.mailagent.agent.application.port.out.ToolCallAudit;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Row of {@code agent_tool_call} (V2): insert-only audit, never read back by the application. */
@Entity
@Table(name = "agent_tool_call")
class ToolCallEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "run_id", nullable = false, updatable = false)
    private UUID runId;

    @Column(name = "iteration", nullable = false, updatable = false)
    private int iteration;

    @Column(name = "tool_name", nullable = false, updatable = false, length = 64)
    private String toolName;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "input", nullable = false, updatable = false)
    private String input;

    @Column(name = "result_items", updatable = false)
    private Integer resultItems;

    @Column(name = "result_chars", updatable = false)
    private Integer resultChars;

    @Column(name = "duration_ms", updatable = false)
    private Integer durationMs;

    @Column(name = "error", updatable = false)
    private String error;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected ToolCallEntity() {
        // for JPA
    }

    ToolCallEntity(ToolCallAudit call) {
        this.runId = call.runId();
        this.iteration = call.iteration();
        this.toolName = call.toolName();
        this.input = call.inputJson();
        this.resultItems = call.resultItems();
        this.resultChars = call.resultChars();
        // the column is an int: a call longer than ~24 days is stored as the maximum
        this.durationMs = (int) Math.min(call.duration().toMillis(), Integer.MAX_VALUE);
        this.error = call.error();
        this.createdAt = call.createdAt();
    }
}
