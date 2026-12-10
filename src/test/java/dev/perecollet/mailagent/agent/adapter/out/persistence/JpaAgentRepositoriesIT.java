package dev.perecollet.mailagent.agent.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.perecollet.mailagent.TestcontainersConfiguration;
import dev.perecollet.mailagent.agent.application.port.out.ConversationRepository;
import dev.perecollet.mailagent.agent.application.port.out.RunRepository;
import dev.perecollet.mailagent.agent.application.port.out.ToolCallAudit;
import dev.perecollet.mailagent.agent.domain.AgentRun;
import dev.perecollet.mailagent.agent.domain.Conversation;
import dev.perecollet.mailagent.agent.domain.RunStatus;
import dev.perecollet.mailagent.agent.domain.TokenUsage;
import dev.perecollet.mailagent.agent.domain.Turn;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Round trips through the JPA adapters against the Flyway schema, with {@code ddl-auto: validate}. Not wrapped in a
 * test transaction, so every read really comes back from the database and not from the persistence context.
 */
@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({JpaConversationRepository.class, JpaRunRepository.class, TestcontainersConfiguration.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class JpaAgentRepositoriesIT {

    private static final long CHAT = 1001L;
    private static final long OTHER_CHAT = 2002L;
    private static final Instant T0 = Instant.parse("2026-03-01T09:00:00Z");
    private static final String MODEL = "claude-haiku-4-5";

    @Autowired
    private ConversationRepository conversations;

    @Autowired
    private RunRepository runs;

    @Autowired
    private JdbcClient jdbc;

    @BeforeEach
    void cleanTables() {
        jdbc.sql("TRUNCATE agent_tool_call, agent_run, conversation_turn, conversation RESTART IDENTITY CASCADE")
                .update();
    }

    // --- conversations ---------------------------------------------------------------------------------------

    @Test
    void openedConversationIsFoundAsTheOpenOneOfItsChat() {
        Conversation opened = conversations.open(CHAT, T0);

        assertThat(opened.id()).isPositive();
        assertThat(opened).isEqualTo(new Conversation(opened.id(), CHAT, T0, null));
        assertThat(conversations.findOpen(CHAT)).contains(opened);
        assertThat(conversations.findOpen(OTHER_CHAT)).isEmpty();
    }

    @Test
    void closedConversationIsNoLongerOpenAndANewOneCanBeOpened() {
        Conversation first = conversations.open(CHAT, T0);

        conversations.close(first.close(T0.plusSeconds(60)));
        Conversation second = conversations.open(CHAT, T0.plusSeconds(120));

        assertThat(conversations.findOpen(CHAT)).contains(second);
        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(jdbc.sql("SELECT closed_at FROM conversation WHERE id = ?").param(first.id())
                .query(Instant.class).single()).isEqualTo(T0.plusSeconds(60));
    }

    @Test
    void secondOpenConversationForTheSameChatIsRejectedByTheDatabase() {
        conversations.open(CHAT, T0);

        assertThatThrownBy(() -> conversations.open(CHAT, T0.plusSeconds(1)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void closingAnOpenConversationIsRejected() {
        Conversation open = conversations.open(CHAT, T0);

        assertThatThrownBy(() -> conversations.close(open)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void closingAnAlreadyClosedConversationIsRejected() {
        Conversation closed = conversations.open(CHAT, T0).close(T0.plusSeconds(60));
        conversations.close(closed);
        Conversation closedLater = new Conversation(closed.id(), CHAT, T0, T0.plusSeconds(120));

        assertThatThrownBy(() -> conversations.close(closedLater)).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.sql("SELECT closed_at FROM conversation WHERE id = ?").param(closed.id())
                .query(Instant.class).single()).isEqualTo(T0.plusSeconds(60));
    }

    @Test
    void recentTurnsReturnsTheLastTurnsOfTheConversationOldestFirst() {
        long id = conversations.open(CHAT, T0).id();
        long otherId = conversations.open(OTHER_CHAT, T0).id();
        Turn q1 = Turn.user("first question", T0.plusSeconds(1));
        Turn a1 = Turn.assistant("first answer", T0.plusSeconds(2));
        Turn q2 = Turn.user("second question", T0.plusSeconds(3));
        Turn a2 = Turn.assistant("second answer", T0.plusSeconds(4));
        conversations.appendTurns(id, List.of(q1, a1));
        conversations.appendTurns(otherId, List.of(Turn.user("other chat", T0.plusSeconds(5))));
        conversations.appendTurns(id, List.of(q2, a2));

        assertThat(conversations.recentTurns(id, 3)).containsExactly(a1, q2, a2);
        assertThat(conversations.recentTurns(id, 10)).containsExactly(q1, a1, q2, a2);
        assertThat(conversations.recentTurns(id, 0)).isEmpty();
    }

    // --- runs ------------------------------------------------------------------------------------------------

    @Test
    void runIsInsertedThenUpdatedInPlace() {
        long conversationId = conversations.open(CHAT, T0).id();
        AgentRun started = AgentRun.start(UUID.randomUUID(), conversationId, MODEL, T0);
        runs.save(started);

        AgentRun finished = started
                .withIteration(new TokenUsage(1200, 80, 3000, 500), new BigDecimal("0.004321"))
                .withIteration(new TokenUsage(300, 150, 3000, 0), new BigDecimal("0.001234"))
                .finish(RunStatus.COMPLETED, T0.plusSeconds(7));
        runs.save(finished);

        assertThat(runs.findById(started.id())).get()
                .usingRecursiveComparison().withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .isEqualTo(finished);
        assertThat(jdbc.sql("SELECT count(*) FROM agent_run").query(Long.class).single()).isOne();
    }

    @Test
    void failedRunKeepsItsErrorAndRunWithoutConversationIsStored() {
        AgentRun failed = AgentRun.start(UUID.randomUUID(), null, MODEL, T0)
                .withIteration(new TokenUsage(10, 0, 0, 0), new BigDecimal("0.000010"))
                .fail("LLM call failed with HTTP 529", T0.plusSeconds(3));

        runs.save(failed);

        assertThat(runs.findById(failed.id())).get()
                .usingRecursiveComparison().withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .isEqualTo(failed);
    }

    @Test
    void unknownRunIsNotFound() {
        assertThat(runs.findById(UUID.randomUUID())).isEmpty();
    }

    @Test
    void costSinceSumsOnlyTheRunsStartedFromThatInstant() {
        assertThat(runs.costSince(T0)).isEqualByComparingTo("0");
        saveRunCosting("0.100000", T0.minusSeconds(1));
        saveRunCosting("0.250000", T0);
        saveRunCosting("0.005000", T0.plusSeconds(3600));

        assertThat(runs.costSince(T0)).isEqualByComparingTo("0.255");
    }

    // --- tool-call audit -------------------------------------------------------------------------------------

    @Test
    void toolCallsAreAuditedWithTheirJsonInput() {
        AgentRun run = AgentRun.start(UUID.randomUUID(), null, MODEL, T0);
        runs.save(run);

        runs.recordToolCall(new ToolCallAudit(run.id(), 1, "search_emails", "{\"query\": \"invoice\"}",
                3, 1500, Duration.ofMillis(42), null, T0.plusSeconds(1)));
        runs.recordToolCall(new ToolCallAudit(run.id(), 2, "get_email", "{\"id\": 7}",
                null, null, Duration.ofMillis(5), "Invalid arguments", T0.plusSeconds(2)));

        List<Map<String, Object>> rows = jdbc.sql("""
                        SELECT iteration, tool_name, input->>'query' AS query, input->>'id' AS email_id, result_items,
                               result_chars, duration_ms, error, created_at
                        FROM agent_tool_call WHERE run_id = ? ORDER BY id""")
                .param(run.id())
                .query().listOfRows();
        assertThat(rows).hasSize(2);
        assertThat(rows.getFirst())
                .containsEntry("iteration", 1).containsEntry("tool_name", "search_emails")
                .containsEntry("query", "invoice").containsEntry("result_items", 3)
                .containsEntry("result_chars", 1500).containsEntry("duration_ms", 42)
                .containsEntry("error", null);
        assertThat(rows.get(1))
                .containsEntry("tool_name", "get_email").containsEntry("email_id", "7")
                .containsEntry("result_items", null).containsEntry("error", "Invalid arguments");
    }

    @Test
    void toolCallOfAnUnknownRunIsRejected() {
        ToolCallAudit orphan = new ToolCallAudit(UUID.randomUUID(), 1, "search_emails", "{}",
                0, 2, Duration.ZERO, null, T0);

        assertThatThrownBy(() -> runs.recordToolCall(orphan)).isInstanceOf(DataIntegrityViolationException.class);
    }

    private void saveRunCosting(String cost, Instant startedAt) {
        runs.save(AgentRun.start(UUID.randomUUID(), null, MODEL, startedAt)
                .withIteration(TokenUsage.ZERO, new BigDecimal(cost)));
    }
}
