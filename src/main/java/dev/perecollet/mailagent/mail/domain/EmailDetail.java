package dev.perecollet.mailagent.mail.domain;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;

/**
 * One email with headers, stripped body and attachments (design §7, {@code get_email}).
 *
 * @param sender        display name and address, or the address alone; null if the email has no sender
 * @param bodyStripped  at most {@value #MAX_BODY_CHARS} characters; may be null
 * @param bodyTruncated the body was cut, here or at ingestion
 */
public record EmailDetail(
        long id,
        OffsetDateTime date,
        String account,
        Direction direction,
        String sender,
        List<String> to,
        List<String> cc,
        String subject,
        boolean read,
        String bodyStripped,
        boolean bodyTruncated,
        List<AttachmentRef> attachments) implements EmailView {

    public static final int MAX_BODY_CHARS = 4_000;

    public EmailDetail {
        Objects.requireNonNull(date, "date");
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(direction, "direction");
        to = to == null ? List.of() : List.copyOf(to);
        cc = cc == null ? List.of() : List.copyOf(cc);
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
        if (bodyStripped != null && bodyStripped.length() > MAX_BODY_CHARS) {
            throw new IllegalArgumentException("body longer than %d characters".formatted(MAX_BODY_CHARS));
        }
    }
}
