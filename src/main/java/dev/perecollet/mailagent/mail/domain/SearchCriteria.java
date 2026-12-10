package dev.perecollet.mailagent.mail.domain;

import java.time.LocalDate;

/**
 * Filters of {@code search_emails} (design §7). Text filters are trimmed and blank ones become {@code null}
 * (no filter). Dates are calendar dates in the user's zone, both inclusive. {@code hasAttachments}: {@code true}
 * only with attachments, {@code false} only without, {@code null} either. {@code limit} defaults to
 * {@link QueryLimits#DEFAULT_LIMIT} and must be in {@code 1..}{@link QueryLimits#MAX_LIMIT}.
 */
public record SearchCriteria(
        String account,
        String from,
        String to,
        String subject,
        String text,
        Direction direction,
        LocalDate since,
        LocalDate until,
        boolean unreadOnly,
        Boolean hasAttachments,
        Integer limit) {

    public SearchCriteria {
        account = QueryLimits.blankToNull(account);
        from = QueryLimits.blankToNull(from);
        to = QueryLimits.blankToNull(to);
        subject = QueryLimits.blankToNull(subject);
        text = QueryLimits.blankToNull(text);
        QueryLimits.requireOrdered(since, until);
        limit = QueryLimits.limit(limit, "limit");
    }
}
