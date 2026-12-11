package dev.perecollet.mailagent.agent.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * One message of a {@link Conversation}: the user's question or the assistant's final answer.
 *
 * <p>Only text is kept (design D8): {@code tool_use} and {@code tool_result} blocks live inside a run and never
 * reach the history, so later turns carry no email content. The content never holds NUL, which Postgres cannot
 * store in text.
 */
public record Turn(Role role, String content, Instant createdAt) {

    /** Author of a turn; the values match the {@code conversation_turn.role} check constraint. */
    public enum Role {
        USER,
        ASSISTANT
    }

    public Turn {
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(content, "content");
        if (content.isBlank()) {
            throw new IllegalArgumentException("content must not be blank");
        }
        if (content.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("content must not contain NUL characters");
        }
        Objects.requireNonNull(createdAt, "createdAt");
    }

    public static Turn user(String content, Instant createdAt) {
        return new Turn(Role.USER, content, createdAt);
    }

    public static Turn assistant(String content, Instant createdAt) {
        return new Turn(Role.ASSISTANT, content, createdAt);
    }
}
