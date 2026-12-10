package dev.perecollet.mailagent.agent.domain;

import java.util.List;
import java.util.Objects;

/**
 * What the agent answers to one question (design §8).
 *
 * <p>Only {@link RunStatus#COMPLETED} and {@link RunStatus#MAX_ITERATIONS} carry an answer. For
 * {@link RunStatus#BUDGET_EXCEEDED} and {@link RunStatus#FAILED} the text is empty and the caller tells the user in
 * its own words, so no model output and no internal detail reaches them.
 *
 * @param status     how the run ended; never {@link RunStatus#RUNNING}
 * @param text       the answer with its citations resolved by {@link ReplyReferences}; empty without an answer
 * @param references the emails and attachments cited in {@code text}, numbered from 1
 */
public record AgentReply(RunStatus status, String text, List<ReplyReferences.Reference> references) {

    public AgentReply {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(text, "text");
        references = List.copyOf(references);
        if (!status.isFinished()) {
            throw new IllegalArgumentException("A reply needs a finished run");
        }
        if (hasAnswer(status) == text.isBlank()) {
            throw new IllegalArgumentException("Only a COMPLETED or MAX_ITERATIONS reply has text, and it must");
        }
        if (!hasAnswer(status) && !references.isEmpty()) {
            throw new IllegalArgumentException("A reply without an answer has no references");
        }
    }

    /** A reply with the model's answer, its citations already resolved. */
    public static AgentReply answer(RunStatus status, ReplyReferences resolved) {
        return new AgentReply(status, resolved.text(), resolved.references());
    }

    /** Today's spend already reached the daily budget: no API call was made. */
    public static AgentReply budgetExceeded() {
        return new AgentReply(RunStatus.BUDGET_EXCEEDED, "", List.of());
    }

    /** The run failed; the cause is logged and stored in the run, never shown. */
    public static AgentReply failed() {
        return new AgentReply(RunStatus.FAILED, "", List.of());
    }

    private static boolean hasAnswer(RunStatus status) {
        return status == RunStatus.COMPLETED || status == RunStatus.MAX_ITERATIONS;
    }
}
