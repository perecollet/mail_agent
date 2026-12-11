package dev.perecollet.mailagent.mail.adapter.out.persistence;

import dev.perecollet.mailagent.mail.domain.PrivacyPolicy;
import dev.perecollet.mailagent.mail.domain.UnansweredCriteria;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * SQL of {@code find_unanswered} (design §6.1, Unanswered): live {@code OUTBOUND} emails with a Message-ID and a
 * recipient who is not the user, with no later live {@code INBOUND} email, in any account, naming them in
 * {@code in_reply_to} or {@code references_ids}. Deduplicated (design D5), newest first.
 *
 * <p>An email without Message-ID is left out: a reply to it cannot be detected, so it would always look
 * unanswered.
 *
 * <p>With a {@code to} filter, protected emails (design D6) are left out in SQL: the model chooses that text, so
 * it could otherwise learn a protected recipient. Without it the query is a fixed predicate and protected emails
 * stay in, to be redacted by the service.
 */
record UnansweredSql(String sql, Map<String, Object> params) {

    static final String SENT = "e.direction = 'OUTBOUND'";
    static final String HAS_MESSAGE_ID = "e.message_id IS NOT NULL";
    /** At least one {@code To}/{@code Cc} recipient is not the user (own addresses are lowercase). */
    static final String TO_SOMEONE_ELSE = "EXISTS (SELECT 1 FROM unnest(e.to_addresses || e.cc_addresses)"
            + " AS r(address) WHERE lower(r.address) <> ALL (CAST(:own AS text[])))";
    /**
     * Two separate checks, so each can use its index ({@code ix_email_in_reply_to}, GIN
     * {@code ix_email_references}).
     */
    static final String NO_REPLY_BY_IN_REPLY_TO = """
            NOT EXISTS (SELECT 1 FROM email r
                                      WHERE r.in_reply_to = e.message_id AND r.direction = 'INBOUND'
                                        AND r.deleted_at IS NULL AND r.received_at > e.received_at)""";
    static final String NO_REPLY_BY_REFERENCES = """
            NOT EXISTS (SELECT 1 FROM email r
                                      WHERE r.references_ids @> ARRAY[e.message_id] AND r.direction = 'INBOUND'
                                        AND r.deleted_at IS NULL AND r.received_at > e.received_at)""";
    static final String OLD_ENOUGH = "e.received_at <= :ageCutoff";

    static final int SNIPPET_SOURCE_CHARS = 500;

    UnansweredSql {
        Objects.requireNonNull(sql, "sql");
        params = Map.copyOf(params);
    }

    static UnansweredSql of(UnansweredCriteria criteria, ZoneId zone, Instant now, List<String> ownAddresses,
            PrivacyPolicy privacy) {
        Objects.requireNonNull(criteria, "criteria");
        Objects.requireNonNull(zone, "zone");
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(privacy, "privacy");
        Map<String, Object> params = new LinkedHashMap<>();
        List<String> filters = buildFilters(criteria, zone, now, params);
        if (criteria.to() != null) {
            PrivacySql.excludeProtected(privacy, filters, params);
        }
        params.put("own", ownAddresses.toArray(String[]::new));
        params.put("limit", criteria.limit());
        String sql = EmailSql.deduplicatedPage("", EmailSql.bodyLeft(SNIPPET_SOURCE_CHARS),
                String.join("\n                         AND ", filters),
                "e.id",
                "d.received_at DESC, d.id DESC",
                ":limit",
                "e.received_at DESC, e.id DESC");
        return new UnansweredSql(sql, params);
    }

    private static List<String> buildFilters(
            UnansweredCriteria criteria, ZoneId zone, Instant now, Map<String, Object> params) {
        List<String> filters = new ArrayList<>();
        filters.add(SqlFilters.NOT_DELETED);
        filters.add(SENT);
        filters.add(HAS_MESSAGE_ID);
        filters.add(TO_SOMEONE_ELSE);
        SqlFilters.account(criteria.account(), filters, params);
        SqlFilters.to(criteria.to(), filters, params);
        SqlFilters.dateRange(criteria.since(), criteria.until(), zone, filters, params);
        if (criteria.minAgeHours() != null) {
            filters.add(OLD_ENOUGH);
            params.put("ageCutoff", SqlFilters.utc(now.minus(Duration.ofHours(criteria.minAgeHours()))));
        }
        filters.add(NO_REPLY_BY_IN_REPLY_TO);
        filters.add(NO_REPLY_BY_REFERENCES);
        return filters;
    }
}
