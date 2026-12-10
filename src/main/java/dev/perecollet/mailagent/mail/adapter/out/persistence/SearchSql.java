package dev.perecollet.mailagent.mail.adapter.out.persistence;

import dev.perecollet.mailagent.mail.domain.SearchCriteria;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * SQL text and parameters of one {@code search_emails} query (design §6.1, §7).
 *
 * <p>Each non-null filter adds one constant fragment with named parameters; user text only ever travels as a
 * parameter value, never in the SQL. Account, {@code to} and date filters come from {@link SqlFilters}. The
 * {@code from} and {@code subject} expressions are byte-for-byte those of the V1 trigram indexes
 * ({@code ix_email_from_trgm}, {@code ix_email_subject_trgm}) so the planner can use them.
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
    static final String DIRECTION = "e.direction = :direction";
    static final String UNREAD = "NOT e.is_seen";
    static final String HAS_ATTACHMENTS = "e.has_attachments";
    static final String NO_ATTACHMENTS = "NOT e.has_attachments";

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
        filters.add(SqlFilters.NOT_DELETED);
        SqlFilters.account(criteria.account(), filters, params);
        if (criteria.direction() != null) {
            filters.add(DIRECTION);
            params.put("direction", criteria.direction().name());
        }
        if (criteria.from() != null) {
            filters.add(FROM);
            params.put("fromPattern", SqlFilters.containsPattern(criteria.from()));
        }
        SqlFilters.to(criteria.to(), filters, params);
        if (criteria.subject() != null) {
            filters.add(SUBJECT);
            params.put("subjectPattern", SqlFilters.containsPattern(criteria.subject()));
        }
        if (criteria.text() != null) {
            filters.add(TEXT);
            params.put("text", criteria.text());
        }
        SqlFilters.dateRange(criteria.since(), criteria.until(), zone, filters, params);
        if (criteria.unreadOnly()) {
            filters.add(UNREAD);
        }
        if (criteria.hasAttachments() != null) {
            filters.add(criteria.hasAttachments() ? HAS_ATTACHMENTS : NO_ATTACHMENTS);
        }
        return filters;
    }
}
