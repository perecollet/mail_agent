package dev.perecollet.mailagent.mail.application.port.in;

import dev.perecollet.mailagent.mail.domain.DayDigest;
import dev.perecollet.mailagent.mail.domain.DayDigestCriteria;

/** {@code get_day_digest}: totals, important emails and the rest grouped by sender. */
public interface GetDayDigest {

    DayDigest get(DayDigestCriteria criteria);
}
