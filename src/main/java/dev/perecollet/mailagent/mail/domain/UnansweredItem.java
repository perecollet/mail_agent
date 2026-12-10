package dev.perecollet.mailagent.mail.domain;

import java.util.Objects;

/**
 * A sent email without a reply (design §7, {@code find_unanswered}).
 *
 * @param email       an {@link EmailSummary} or a {@link ProtectedEmail}
 * @param daysWaiting whole days since it was sent, never negative
 */
public record UnansweredItem(EmailView email, long daysWaiting) {

    public UnansweredItem {
        Objects.requireNonNull(email, "email");
        if (email instanceof EmailDetail) {
            throw new IllegalArgumentException("an unanswered item holds a summary or a protected email");
        }
        if (daysWaiting < 0) {
            throw new IllegalArgumentException("daysWaiting must not be negative");
        }
    }
}
