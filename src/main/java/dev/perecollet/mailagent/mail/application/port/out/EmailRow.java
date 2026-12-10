package dev.perecollet.mailagent.mail.application.port.out;

import dev.perecollet.mailagent.mail.domain.Direction;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * One deduplicated email of the index (design D5) with the signals the service needs. Raw data: it may belong to
 * a protected sender, so it never leaves the application layer; {@code MailQueryService} redacts it.
 *
 * @param fromAddress        sender address, lowercase; null if the email has no sender
 * @param directRecipient    one of the user's addresses is in {@code To}
 * @param knownCorrespondent the user has written to the sender (subquery over {@code OUTBOUND}, design D7)
 */
public record EmailRow(
        long id,
        String account,
        Direction direction,
        String fromAddress,
        String fromName,
        List<String> to,
        List<String> cc,
        String subject,
        Instant receivedAt,
        boolean seen,
        boolean hasAttachments,
        String bodyStripped,
        boolean bodyTruncated,
        boolean providerImportant,
        boolean hasListUnsubscribe,
        boolean directRecipient,
        boolean knownCorrespondent) {

    public EmailRow {
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(receivedAt, "receivedAt");
        to = to == null ? List.of() : List.copyOf(to);
        cc = cc == null ? List.of() : List.copyOf(cc);
    }

    /** Never prints addresses, subject or body: rows may belong to protected senders. */
    @Override
    public String toString() {
        return "EmailRow[id=%d, account=%s, direction=%s]".formatted(id, account, direction);
    }
}
