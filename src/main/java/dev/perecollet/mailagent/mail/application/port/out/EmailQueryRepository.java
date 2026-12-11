package dev.perecollet.mailagent.mail.application.port.out;

import dev.perecollet.mailagent.mail.domain.AttachmentLocation;
import dev.perecollet.mailagent.mail.domain.SearchCriteria;
import dev.perecollet.mailagent.mail.domain.UnansweredCriteria;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/**
 * Read-only queries over the email index. Every list is deduplicated by Message-ID (design D5) and excludes
 * emails deleted on the server. Calendar dates are interpreted in {@code zone}. Rows are raw: redaction is the
 * service's job.
 */
public interface EmailQueryRepository {

    /** Matching emails, newest first, at most {@code criteria.limit()}. */
    List<EmailRow> search(SearchCriteria criteria, ZoneId zone);

    /** The email with its whole stripped body; empty if unknown or deleted. */
    Optional<EmailRow> findEmail(long id);

    /** Non-inline attachments of a live email, in ingestion order; empty if unknown or deleted. */
    List<AttachmentRow> findAttachments(long emailId);

    /**
     * Server location of a non-inline attachment of a live email, for the bot's download button; empty if the
     * attachment is unknown or inline, or its email is deleted.
     */
    Optional<AttachmentLocation> findAttachmentLocation(long attachmentId);

    /**
     * The thread of {@code emailId}, oldest first: the email itself, always, plus the newest other messages of
     * the thread, {@code max} rows in all. Empty if the email does not exist or is deleted.
     *
     * @throws IllegalArgumentException if {@code max} is not positive
     */
    List<EmailRow> findThread(long emailId, int max);

    /**
     * Sent emails without a reply since {@code criteria.since()} (never null here), at most
     * {@code criteria.limit()}; {@code now} anchors {@code minAgeHours}.
     */
    List<EmailRow> findUnanswered(UnansweredCriteria criteria, ZoneId zone, Instant now);

    /**
     * Every email received or sent on the local day {@code date} in {@code zone}, optionally of one account,
     * newest first, without limit (the digest totals count them all).
     */
    List<EmailRow> findDay(LocalDate date, String account, ZoneId zone);
}
