package dev.perecollet.mailagent.mail.domain;

import java.time.OffsetDateTime;

/**
 * One email as a query returns it: either the full projection the caller asked for, or {@link ProtectedEmail}
 * when the email is protected (design D6). Sealed, so every consumer handles the redacted case.
 *
 * <p>{@code date} is {@code received_at} in the configured time zone.
 */
public sealed interface EmailView permits EmailSummary, EmailDetail, ProtectedEmail {

    long id();

    OffsetDateTime date();

    String account();
}
