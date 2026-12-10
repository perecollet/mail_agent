package dev.perecollet.mailagent.mail.domain;

import java.time.OffsetDateTime;
import java.util.Objects;

/**
 * A protected email (design D6, §7.1): only id, date and account. The serializer adds {@code "protected": true}.
 */
public record ProtectedEmail(long id, OffsetDateTime date, String account) implements EmailView {

    public ProtectedEmail {
        Objects.requireNonNull(date, "date");
        Objects.requireNonNull(account, "account");
    }
}
