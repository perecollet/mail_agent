package dev.perecollet.mailagent.mail.adapter.out.persistence;

import dev.perecollet.mailagent.mail.domain.SearchCriteria;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * SQL text and parameters of one {@code search_emails} query (design §6.1, §7).
 *
 * <p>Each non-null filter adds one constant fragment with named parameters; user text only ever travels as a
 * parameter value, never in the SQL. The {@code from} and {@code subject} expressions are byte-for-byte those of
 * the V1 trigram indexes ({@code ix_email_from_trgm}, {@code ix_email_subject_trgm}) so the planner can use them.
 *
 * <p>Shape: filter, then deduplicate by Message-ID (design D5; the lowest id, i.e. the first copy ingested, wins;
 * rows without Message-ID never collapse), then order and limit, and only then compute the importance signals
 * for the rows of the page.
 */
record SearchSql(String sql, Map<String, Object> params) {

    static final String TEXT = "e.search_vector @@ websearch_to_tsquery('simple', immutable_unaccent(:text))";
    static final String FROM = "immutable_unaccent(coalesce(from_name, '') || ' ' || coalesce(from_address, ''))"
            + " ILIKE immutable_unaccent(:fromPattern)";
    static final String SUBJECT = "immutable_unaccent(coalesce(subject, '')) ILIKE immutable_unaccent(:subjectPattern)";
    static final String TO_EXACT = "e.to_addresses @> ARRAY[CAST(:toExact AS text)]";
    static final String TO_FRAGMENT =
            "EXISTS (SELECT 1 FROM unnest(e.to_addresses) AS a(address) WHERE a.address ILIKE :toPattern)";
    static final String ACCOUNT = "e.account_id = :account";
    static final String DIRECTION = "e.direction = :direction";
    static final String UNREAD = "NOT e.is_seen";
    static final String HAS_ATTACHMENTS = "e.has_attachments";
    static final String SINCE = "e.received_at >= :since";
    static final String UNTIL = "e.received_at < :untilExclusive";
    static final String NOT_DELETED = "e.deleted_at IS NULL";

    static final int SNIPPET_SOURCE_CHARS = 500;

    SearchSql {
        Objects.requireNonNull(sql, "sql");
        params = Map.copyOf(params);
    }

    static SearchSql of(SearchCriteria criteria, ZoneId zone, List<String> ownAddresses) {
        Objects.requireNonNull(criteria, "criteria");
        Objects.requireNonNull(zone, "zone");
        Map<String, Object> params = new LinkedHashMap<>();
        List<String> filters = buildFilters(criteria, zone, params);
        params.put("own", ownAddresses.toArray(String[]::new));
        params.put("limit", criteria.limit());
        String sql = EmailSql.deduplicatedPage("", EmailSql.bodyLeft(SNIPPET_SOURCE_CHARS),
                String.join("\n                         AND ", filters),
                "e.id",
                "d.received_at DESC, d.id DESC",
                ":limit",
                "e.received_at DESC, e.id DESC");
        return new SearchSql(sql, params);
    }

    /** One fragment per filter, always starting with the deleted-row exclusion. */
    private static List<String> buildFilters(SearchCriteria criteria, ZoneId zone, Map<String, Object> params) {
        List<String> filters = new ArrayList<>();
        filters.add(NOT_DELETED);
        if (criteria.account() != null) {
            filters.add(ACCOUNT);
            params.put("account", criteria.account());
        }
        if (criteria.direction() != null) {
            filters.add(DIRECTION);
            params.put("direction", criteria.direction().name());
        }
        if (criteria.from() != null) {
            filters.add(FROM);
            params.put("fromPattern", containsPattern(criteria.from()));
        }
        if (criteria.to() != null) {
            if (isAddress(criteria.to())) {
                filters.add(TO_EXACT);
                params.put("toExact", criteria.to().strip().toLowerCase(Locale.ROOT));
            } else {
                filters.add(TO_FRAGMENT);
                params.put("toPattern", containsPattern(criteria.to()));
            }
        }
        if (criteria.subject() != null) {
            filters.add(SUBJECT);
            params.put("subjectPattern", containsPattern(criteria.subject()));
        }
        if (criteria.text() != null) {
            filters.add(TEXT);
            params.put("text", criteria.text());
        }
        if (criteria.since() != null) {
            filters.add(SINCE);
            params.put("since", utc(criteria.since().atStartOfDay(zone).toInstant()));
        }
        if (criteria.until() != null) {
            filters.add(UNTIL);
            params.put("untilExclusive", utc(criteria.until().plusDays(1).atStartOfDay(zone).toInstant()));
        }
        if (criteria.unreadOnly()) {
            filters.add(UNREAD);
        }
        if (criteria.hasAttachments()) {
            filters.add(HAS_ATTACHMENTS);
        }
        return filters;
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

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
