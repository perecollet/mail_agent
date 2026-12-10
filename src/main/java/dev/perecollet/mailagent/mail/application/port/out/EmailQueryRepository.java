package dev.perecollet.mailagent.mail.application.port.out;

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

    Optional<EmailRow> findEmail(long id);

    List<AttachmentRow> findAttachments(long emailId);

    /** The thread of {@code emailId}, oldest first, at most {@code max} rows; empty if the email does not exist. */
    List<EmailRow> findThread(long emailId, int max);

    /**
     * Sent emails without a reply since {@code criteria.since()} (never null here), at most
     * {@code criteria.limit()}; {@code now} anchors {@code minAgeHours}.
     */
    List<EmailRow> findUnanswered(UnansweredCriteria criteria, ZoneId zone, Instant now);

    /** Every email received or sent on {@code date}, optionally of one account, oldest first. */
    List<EmailRow> findDay(LocalDate date, String account, ZoneId zone);
}
