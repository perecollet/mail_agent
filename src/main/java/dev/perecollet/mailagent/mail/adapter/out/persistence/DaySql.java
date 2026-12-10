package dev.perecollet.mailagent.mail.adapter.out.persistence;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * SQL of {@code get_day_digest} (design §6.1, Day digest): every live email of one local day in {@code zone}, both
 * directions, optionally of one account, deduplicated (design D5), newest first.
 *
 * <p>No limit: the digest totals must count every email of the day. A day of a personal mailbox is assumed to be
 * small; if a cap is ever needed, it must not falsify the totals (count separately).
 */
record DaySql(String sql, Map<String, Object> params) {

    static final int SNIPPET_SOURCE_CHARS = 500;

    DaySql {
        Objects.requireNonNull(sql, "sql");
        params = Map.copyOf(params);
    }

    static DaySql of(LocalDate date, String account, ZoneId zone, List<String> ownAddresses) {
        Objects.requireNonNull(date, "date");
        Objects.requireNonNull(zone, "zone");
        Map<String, Object> params = new LinkedHashMap<>();
        List<String> filters = new ArrayList<>();
        filters.add(SqlFilters.NOT_DELETED);
        SqlFilters.account(account, filters, params);
        SqlFilters.dateRange(date, date, zone, filters, params);
        params.put("own", ownAddresses.toArray(String[]::new));
        String sql = EmailSql.deduplicatedPage("", EmailSql.bodyLeft(SNIPPET_SOURCE_CHARS),
                String.join("\n                         AND ", filters),
                "e.id",
                "d.received_at DESC, d.id DESC",
                EmailSql.NO_LIMIT,
                "e.received_at DESC, e.id DESC");
        return new DaySql(sql, params);
    }
}
