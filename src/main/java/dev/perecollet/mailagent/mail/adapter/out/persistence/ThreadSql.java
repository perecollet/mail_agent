package dev.perecollet.mailagent.mail.adapter.out.persistence;

import dev.perecollet.mailagent.mail.domain.PrivacyPolicy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * SQL of {@code get_thread} (design §6.1, Threads). Both queries deduplicate (design D5) preferring the seed's own
 * copy, keep the seed plus the newest other messages up to {@code :max}, and return them oldest first. The seed
 * is always in the result, so the service can check whether it is protected without another query.
 */
record ThreadSql(String sql, Map<String, Object> params) {

    /**
     * Rows followed per Message-ID and per relation (the newest ones), so one very popular id cannot explode the
     * walk. Ids only reachable through older rows beyond the cap are not collected.
     */
    static final int FANOUT = 100;

    static final int SNIPPET_SOURCE_CHARS = 500;

    /**
     * Ids reachable from the seed through {@code message_id}, {@code in_reply_to} and {@code references_ids}, in
     * both directions. {@code UNION} (not {@code UNION ALL}) drops ids already seen, so cycles terminate.
     */
    private static final String HEADER_IDS = """
            WITH RECURSIVE thread_ids(id) AS (
                SELECT n.id
                  FROM email s
                  CROSS JOIN LATERAL unnest(ARRAY[s.message_id, s.in_reply_to] || s.references_ids) AS n(id)
                 WHERE s.id = :id AND s.deleted_at IS NULL AND n.id IS NOT NULL AND n.id <> ''
                UNION
                SELECT n.id
                  FROM thread_ids t
                  CROSS JOIN LATERAL (
                        (SELECT x.message_id, x.in_reply_to, x.references_ids FROM email x
                          WHERE x.message_id = t.id AND x.deleted_at IS NULL
                          ORDER BY x.received_at DESC, x.id DESC LIMIT :fanout)
                        UNION ALL
                        (SELECT x.message_id, x.in_reply_to, x.references_ids FROM email x
                          WHERE x.in_reply_to = t.id AND x.deleted_at IS NULL
                          ORDER BY x.received_at DESC, x.id DESC LIMIT :fanout)
                        UNION ALL
                        (SELECT x.message_id, x.in_reply_to, x.references_ids FROM email x
                          WHERE x.references_ids @> ARRAY[t.id] AND x.deleted_at IS NULL
                          ORDER BY x.received_at DESC, x.id DESC LIMIT :fanout)
                  ) r
                  CROSS JOIN LATERAL unnest(ARRAY[r.message_id, r.in_reply_to] || r.references_ids) AS n(id)
                 WHERE n.id IS NOT NULL AND n.id <> ''
            )""";

    private static final String HEADER_MEMBERS = """
            e.deleted_at IS NULL
                         AND e.id IN (SELECT CAST(:id AS bigint)
                                      UNION
                                      SELECT m.id FROM email m JOIN thread_ids t ON m.message_id = t.id
                                       WHERE m.deleted_at IS NULL)""";

    /** The seed's normalized subject, time and participants other than the user. */
    private static final String SUBJECT_SEED = """
            WITH seed AS (
                SELECT s.id, lower(s.subject_normalized) AS subject, s.received_at,
                       ARRAY(SELECT a FROM unnest(ARRAY[s.from_address] || s.to_addresses || s.cc_addresses) AS u(a)
                              WHERE a IS NOT NULL AND a <> ALL (CAST(:own AS text[]))) AS others
                  FROM email s
                 WHERE s.id = :id AND s.deleted_at IS NULL
                   AND s.subject_normalized IS NOT NULL AND btrim(s.subject_normalized) <> ''
            )""";

    private static final String SUBJECT_MEMBERS = """
            e.deleted_at IS NULL AND (e.id = :id OR EXISTS (
                             SELECT 1 FROM seed s
                              WHERE lower(e.subject_normalized) = s.subject
                                AND NOT e.has_list_unsubscribe
                                AND e.received_at BETWEEN s.received_at - interval '720 hours'
                                                      AND s.received_at + interval '720 hours'
                                AND ARRAY(SELECT a FROM unnest(ARRAY[e.from_address] || e.to_addresses
                                                                || e.cc_addresses) AS u(a)
                                           WHERE a IS NOT NULL AND a <> ALL (CAST(:own AS text[]))) && s.others)
                             AND %s)""".formatted(PrivacySql.NOT_PROTECTED);

    /** Prefer the seed's own copy, then the first copy ingested. */
    private static final String PREFER_SEED = "(e.id = :id) DESC, e.id";

    ThreadSql {
        params = Map.copyOf(params);
    }

    /** The thread by headers; an unknown or deleted seed yields no rows. */
    static ThreadSql byHeaders(long id, int max, List<String> ownAddresses) {
        return new ThreadSql(page(HEADER_IDS, HEADER_MEMBERS),
                Map.of("id", id, "max", max, "fanout", FANOUT, "own", ownAddresses.toArray(String[]::new)));
    }

    /**
     * Fallback when headers find nothing but the seed: same normalized subject (case-insensitive, non-empty),
     * within 720 hours of the seed, not a newsletter ({@code has_list_unsubscribe}), sharing at least one
     * participant who is not the user. No index serves {@code lower(subject_normalized)}: a scan, acceptable at
     * this size.
     *
     * <p>Protected emails (design D6) other than the seed are left out: the seed's subject may have been written
     * by an attacker, and a redacted match would still reveal that a protected email shares it.
     */
    static ThreadSql bySubject(long id, int max, List<String> ownAddresses, PrivacyPolicy privacy) {
        Map<String, Object> params = new HashMap<>();
        params.put("id", id);
        params.put("max", max);
        params.put("own", ownAddresses.toArray(String[]::new));
        PrivacySql.params(privacy, params);
        return new ThreadSql(page(SUBJECT_SEED, SUBJECT_MEMBERS), params);
    }

    private static String page(String with, String members) {
        return EmailSql.deduplicatedPage(with, EmailSql.bodyLeft(SNIPPET_SOURCE_CHARS), members, PREFER_SEED,
                "(d.id = :id) DESC, d.received_at DESC, d.id DESC", ":max", "e.received_at, e.id");
    }
}
