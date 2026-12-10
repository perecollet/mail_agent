package dev.perecollet.mailagent.mail.domain;

import java.time.LocalDate;

/**
 * Filters of {@code find_unanswered} (design §7). {@code since} may be null: the service fills in today minus
 * 14 days. {@code minAgeHours}, when given, must not be negative. {@code limit} as in {@link SearchCriteria}.
 */
public record UnansweredCriteria(
        LocalDate since,
        LocalDate until,
        String account,
        String to,
        Integer minAgeHours,
        Integer limit) {

    public UnansweredCriteria {
        account = QueryLimits.blankToNull(account);
        to = QueryLimits.blankToNull(to);
        QueryLimits.requireOrdered(since, until);
        if (minAgeHours != null && minAgeHours < 0) {
            throw new IllegalArgumentException("minAgeHours must not be negative");
        }
        limit = QueryLimits.limit(limit, "limit");
    }

    /** The same criteria starting on {@code since}. */
    public UnansweredCriteria withSince(LocalDate since) {
        return new UnansweredCriteria(since, until, account, to, minAgeHours, limit);
    }
}
