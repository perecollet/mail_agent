package dev.perecollet.mailagent.agent.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * The conversation of one Telegram chat. A chat has at most one open conversation; {@code /reset} closes it and
 * the next question opens a new one.
 *
 * @param closedAt {@code null} while the conversation is open
 */
public record Conversation(long id, long chatId, Instant startedAt, Instant closedAt) {

    public Conversation {
        if (id < 1) {
            throw new IllegalArgumentException("id must be positive: " + id);
        }
        Objects.requireNonNull(startedAt, "startedAt");
        if (closedAt != null && closedAt.isBefore(startedAt)) {
            throw new IllegalArgumentException("closedAt is before startedAt");
        }
    }

    public boolean isOpen() {
        return closedAt == null;
    }

    public Conversation close(Instant at) {
        Objects.requireNonNull(at, "at");
        if (!isOpen()) {
            throw new IllegalStateException("Conversation " + id + " is already closed");
        }
        return new Conversation(id, chatId, startedAt, at);
    }
}
