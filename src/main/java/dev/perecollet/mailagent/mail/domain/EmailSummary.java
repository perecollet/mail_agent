package dev.perecollet.mailagent.mail.domain;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;

/**
 * Compact projection of an email for lists (design §7).
 *
 * @param sender     display name and address, or the address alone; null if the email has no sender
 * @param recipients at most {@value #MAX_RECIPIENTS} {@code To}/{@code Cc} addresses
 * @param snippet    start of the stripped body, already cut by the caller; may be null
 */
public record EmailSummary(
        long id,
        OffsetDateTime date,
        String account,
        Direction direction,
        String sender,
        List<String> recipients,
        String subject,
        boolean read,
        boolean hasAttachments,
        String snippet) implements EmailView {

    public static final int MAX_RECIPIENTS = 3;

    public EmailSummary {
        Objects.requireNonNull(date, "date");
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(direction, "direction");
        recipients = recipients == null ? List.of() : List.copyOf(recipients);
        if (recipients.size() > MAX_RECIPIENTS) {
            throw new IllegalArgumentException("at most %d recipients".formatted(MAX_RECIPIENTS));
        }
    }
}
