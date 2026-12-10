package dev.perecollet.mailagent.mail.domain;

import java.time.LocalDate;
import java.util.Objects;

/**
 * Parameters of {@code get_day_digest} (design §7): a calendar date in the user's zone, an optional account and
 * how many important emails to list ({@code 1..}{@link QueryLimits#MAX_LIMIT}, default
 * {@link QueryLimits#DEFAULT_LIMIT}).
 */
public record DayDigestCriteria(LocalDate date, String account, Integer maxImportant) {

    public DayDigestCriteria {
        Objects.requireNonNull(date, "date");
        account = QueryLimits.blankToNull(account);
        maxImportant = QueryLimits.limit(maxImportant, "maxImportant");
    }
}
