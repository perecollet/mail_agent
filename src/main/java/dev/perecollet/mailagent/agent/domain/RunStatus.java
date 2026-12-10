package dev.perecollet.mailagent.agent.domain;

/** Lifecycle of one {@link AgentRun}; the values match the {@code agent_run.status} check constraint. */
public enum RunStatus {
    /** The tool-use loop is still going. */
    RUNNING,
    /** The model answered on its own before the iteration cap. */
    COMPLETED,
    /** The iteration cap was reached and a last call without tools produced the answer. */
    MAX_ITERATIONS,
    /** Today's spend had already reached the daily budget, so no API call was made. */
    BUDGET_EXCEEDED,
    /** The run ended with an error. */
    FAILED;

    public boolean isFinished() {
        return this != RUNNING;
    }
}
