package dev.perecollet.mailagent.agent.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AgentRunTest {

    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final String MODEL = "claude-haiku-4-5";
    private static final Instant START = Instant.parse("2026-12-10T09:00:00Z");
    private static final Instant END = START.plusSeconds(4);

    private final AgentRun running = AgentRun.start(ID, 7L, MODEL, START);

    @Test
    void startsRunningWithNothingSpent() {
        assertThat(running.status()).isEqualTo(RunStatus.RUNNING);
        assertThat(running.iterations()).isZero();
        assertThat(running.usage()).isEqualTo(TokenUsage.ZERO);
        assertThat(running.costUsd()).isEqualByComparingTo("0");
        assertThat(running.finishedAt()).isNull();
        assertThat(running.errorMessage()).isNull();
    }

    @Test
    void accumulatesTokensAndCostOfEveryIteration() {
        AgentRun run = running
                .withIteration(new TokenUsage(100, 50, 2_000, 300), new BigDecimal("0.000825"))
                .withIteration(new TokenUsage(400, 80, 2_300, 0), new BigDecimal("0.001030"));

        assertThat(run.iterations()).isEqualTo(2);
        assertThat(run.usage()).isEqualTo(new TokenUsage(500, 130, 4_300, 300));
        assertThat(run.costUsd()).isEqualByComparingTo("0.001855");
    }

    @Test
    void isImmutable() {
        running.withIteration(new TokenUsage(1, 1, 0, 0), new BigDecimal("0.000006"));

        assertThat(running.iterations()).isZero();
        assertThat(running.usage()).isEqualTo(TokenUsage.ZERO);
    }

    @Test
    void finishesCompletedOrAtTheIterationCap() {
        AgentRun completed = running.finish(RunStatus.COMPLETED, END);
        AgentRun capped = running.finish(RunStatus.MAX_ITERATIONS, END);

        assertThat(completed.status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(completed.finishedAt()).isEqualTo(END);
        assertThat(capped.status()).isEqualTo(RunStatus.MAX_ITERATIONS);
    }

    @Test
    void finishOnlyAcceptsAnAnsweredStatus() {
        assertThatIllegalArgumentException().isThrownBy(() -> running.finish(RunStatus.FAILED, END));
        assertThatIllegalArgumentException().isThrownBy(() -> running.finish(RunStatus.RUNNING, END));
    }

    @Test
    void failureKeepsWhatWasAlreadySpent() {
        AgentRun failed = running
                .withIteration(new TokenUsage(100, 0, 0, 0), new BigDecimal("0.000100"))
                .fail("API unavailable", END);

        assertThat(failed.status()).isEqualTo(RunStatus.FAILED);
        assertThat(failed.errorMessage()).isEqualTo("API unavailable");
        assertThat(failed.costUsd()).isEqualByComparingTo("0.000100");
        assertThat(failed.finishedAt()).isEqualTo(END);
    }

    @Test
    void aFinishedRunCannotChange() {
        AgentRun completed = running.finish(RunStatus.COMPLETED, END);

        assertThatIllegalStateException()
                .isThrownBy(() -> completed.withIteration(TokenUsage.ZERO, BigDecimal.ZERO));
        assertThatIllegalStateException().isThrownBy(() -> completed.finish(RunStatus.COMPLETED, END));
        assertThatIllegalStateException().isThrownBy(() -> completed.fail("late", END));
    }

    @Test
    void budgetExceededRunMadeNoCall() {
        AgentRun refused = AgentRun.budgetExceeded(ID, null, MODEL, START);

        assertThat(refused.status()).isEqualTo(RunStatus.BUDGET_EXCEEDED);
        assertThat(refused.iterations()).isZero();
        assertThat(refused.costUsd()).isEqualByComparingTo("0");
        assertThat(refused.finishedAt()).isEqualTo(START);
    }

    @Test
    void rejectsFinishingBeforeStarting() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> running.finish(RunStatus.COMPLETED, START.minusSeconds(1)));
    }

    @Test
    void rejectsABlankErrorMessage() {
        assertThatIllegalArgumentException().isThrownBy(() -> running.fail(" ", END));
    }

    @Test
    void rejectsInconsistentStates() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new AgentRun(ID, null, MODEL, RunStatus.RUNNING, 0, TokenUsage.ZERO,
                        BigDecimal.ZERO, START, END, null));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new AgentRun(ID, null, MODEL, RunStatus.COMPLETED, 0, TokenUsage.ZERO,
                        BigDecimal.ZERO, START, null, null));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new AgentRun(ID, null, MODEL, RunStatus.COMPLETED, 0, TokenUsage.ZERO,
                        BigDecimal.ZERO, START, END, "error"));
    }

    @Test
    void rejectsANegativeIterationCost() {
        AgentRun spent = running.withIteration(TokenUsage.ZERO, new BigDecimal("0.010000"));

        assertThatIllegalArgumentException()
                .isThrownBy(() -> spent.withIteration(TokenUsage.ZERO, new BigDecimal("-0.000001")));
    }

    @Test
    void rejectsInvalidValues() {
        assertThatIllegalArgumentException().isThrownBy(() -> AgentRun.start(ID, 0L, MODEL, START));
        assertThatIllegalArgumentException().isThrownBy(() -> AgentRun.start(ID, null, " ", START));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new AgentRun(ID, null, MODEL, RunStatus.RUNNING, 0, TokenUsage.ZERO,
                        new BigDecimal("-0.01"), START, null, null));
    }
}
