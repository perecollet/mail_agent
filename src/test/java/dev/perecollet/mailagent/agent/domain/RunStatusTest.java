package dev.perecollet.mailagent.agent.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RunStatusTest {

    @Test
    void onlyRunningIsUnfinished() {
        assertThat(RunStatus.RUNNING.isFinished()).isFalse();
        assertThat(RunStatus.COMPLETED.isFinished()).isTrue();
        assertThat(RunStatus.MAX_ITERATIONS.isFinished()).isTrue();
        assertThat(RunStatus.BUDGET_EXCEEDED.isFinished()).isTrue();
        assertThat(RunStatus.FAILED.isFinished()).isTrue();
    }
}
