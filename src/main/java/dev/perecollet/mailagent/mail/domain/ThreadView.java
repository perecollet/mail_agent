package dev.perecollet.mailagent.mail.domain;

import java.util.List;

/**
 * A conversation, oldest first (design §7, {@code get_thread}).
 *
 * @param messages  at most {@value #MAX_MESSAGES}; each an {@link EmailSummary} or a {@link ProtectedEmail}
 * @param truncated the thread has more messages than were returned
 */
public record ThreadView(List<EmailView> messages, boolean truncated) {

    public static final int MAX_MESSAGES = 20;

    public ThreadView {
        messages = List.copyOf(messages);
        if (messages.size() > MAX_MESSAGES) {
            throw new IllegalArgumentException("at most %d messages".formatted(MAX_MESSAGES));
        }
        if (messages.stream().anyMatch(EmailDetail.class::isInstance)) {
            throw new IllegalArgumentException("a thread holds summaries or protected emails, not details");
        }
    }
}
