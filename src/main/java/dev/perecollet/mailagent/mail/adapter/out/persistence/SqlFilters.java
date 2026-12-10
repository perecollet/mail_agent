package dev.perecollet.mailagent.mail.adapter.out.persistence;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Filter fragments shared by the list queries ({@code search_emails}, {@code find_unanswered}). Each helper adds
 * one constant fragment and its named parameters only when the filter is given; user text only ever travels as a
 * parameter value.
 */
final class SqlFilters {

    static final String NOT_DELETED = "e.deleted_at IS NULL";
    static final String ACCOUNT = "e.account_id = :account";
    static final String TO_EXACT = "e.to_addresses @> ARRAY[CAST(:toExact AS text)]";
    static final String TO_FRAGMENT =
            "EXISTS (SELECT 1 FROM unnest(e.to_addresses) AS a(address) WHERE a.address ILIKE :toPattern)";
    static final String SINCE = "e.received_at >= :since";
    static final String UNTIL = "e.received_at < :untilExclusive";

    private SqlFilters() {
    }

    static void account(String account, List<String> filters, Map<String, Object> params) {
        if (account != null) {
            filters.add(ACCOUNT);
            params.put("account", account);
        }
    }

    /** {@code To} only: a whole address exactly (GIN), anything else as a fragment of any {@code To} address. */
    static void to(String to, List<String> filters, Map<String, Object> params) {
        if (to == null) {
            return;
        }
        if (isAddress(to)) {
            filters.add(TO_EXACT);
            params.put("toExact", to.strip().toLowerCase(Locale.ROOT));
        } else {
            filters.add(TO_FRAGMENT);
            params.put("toPattern", containsPattern(to));
        }
    }

    /**
     * Calendar dates in {@code zone}, both inclusive, as {@code [start of since, start of the day after until)}
     * over {@code received_at}: computed here, so 23- and 25-hour days are right.
     */
    static void dateRange(LocalDate since, LocalDate until, ZoneId zone, List<String> filters,
            Map<String, Object> params) {
        if (since != null) {
            filters.add(SINCE);
            params.put("since", utc(since.atStartOfDay(zone).toInstant()));
        }
        if (until != null) {
            filters.add(UNTIL);
            params.put("untilExclusive", utc(until.plusDays(1).atStartOfDay(zone).toInstant()));
        }
    }

    /** {@code %value%} with the LIKE wildcards and the escape character taken literally. */
    static String containsPattern(String value) {
        String escaped = value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + escaped + "%";
    }

    /**
     * A whole address: exactly one {@code @} with text on both sides, and no whitespace. Anything else
     * ({@code @bank.example}, {@code user@}, a name) is a fragment.
     */
    static boolean isAddress(String value) {
        int at = value.indexOf('@');
        return at > 0
                && at == value.lastIndexOf('@')
                && at < value.length() - 1
                && value.chars().noneMatch(Character::isWhitespace);
    }

    /** Timestamps are bound as UTC, as the sync adapter writes them. */
    static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
