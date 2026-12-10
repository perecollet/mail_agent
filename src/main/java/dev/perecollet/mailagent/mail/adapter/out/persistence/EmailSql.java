package dev.perecollet.mailagent.mail.adapter.out.persistence;

/**
 * SQL pieces shared by the email queries, so every query returns the columns {@code JdbcEmailQueryRepository}
 * maps, computes the importance signals the same way (design D7) and deduplicates the same way (design D5).
 */
final class EmailSql {

    /** Raw columns of {@code email e} that every row carries, without the body. */
    static final String COLUMNS = """
            e.id, e.account_id, e.direction, e.from_address, e.from_name, e.to_addresses, e.cc_addresses,
                   e.subject, e.received_at, e.is_seen, e.has_attachments, e.body_truncated,
                   e.is_provider_important, e.has_list_unsubscribe""";

    /** The whole stripped body. */
    static final String FULL_BODY = "e.body_stripped";

    /**
     * Importance signals (design D7), binding {@code :own}: one of the user's addresses is in {@code To}; a live
     * {@code OUTBOUND} email has the sender in {@code To}.
     */
    static final String SIGNALS = """
            (e.to_addresses && CAST(:own AS text[])) AS direct_recipient,
                   (e.from_address IS NOT NULL AND EXISTS (
                       SELECT 1 FROM email o
                        WHERE o.direction = 'OUTBOUND' AND o.deleted_at IS NULL
                          AND o.to_addresses @> ARRAY[e.from_address])) AS known_correspondent""";

    /** {@code LIMIT ALL}: no limit, for queries whose callers must see every row. */
    static final String NO_LIMIT = "ALL";

    /** Groups copies of the same email (design D5); rows without Message-ID never collapse. */
    static final String DEDUP_KEY = "e.message_id, CASE WHEN e.message_id IS NULL THEN e.id END";

    private static final String DEDUPLICATED_PAGE = """
            %s
            SELECT %s,
                   %s,
                   %s
              FROM (
                  SELECT * FROM (
                      SELECT DISTINCT ON (%s)
                             %s, e.body_stripped
                        FROM email e
                       WHERE %s
                       ORDER BY %s, %s
                  ) d
                  ORDER BY %s
                  LIMIT %s
              ) e
             ORDER BY %s
            """;

    private EmailSql() {
    }

    /** The first {@code chars} characters of the stripped body. */
    static String bodyLeft(int chars) {
        return "left(e.body_stripped, %d) AS body_stripped".formatted(chars);
    }

    /**
     * Filter, deduplicate, keep one page, then compute the signals for that page only.
     *
     * @param with        a {@code WITH} clause the filter refers to, or an empty string
     * @param body        the body column expression, e.g. {@link #bodyLeft(int)} or {@link #FULL_BODY}
     * @param where       the filter over {@code email e}, before deduplication
     * @param preference  {@code ORDER BY} terms choosing which copy of a duplicated email is kept
     * @param pageOrder   order over the deduplicated rows ({@code d}) that decides which rows the page keeps
     * @param limit       the page size: a {@code :parameter}, or {@code ALL} for no limit
     * @param resultOrder order of the returned rows ({@code e})
     */
    static String deduplicatedPage(String with, String body, String where, String preference, String pageOrder,
            String limit, String resultOrder) {
        return DEDUPLICATED_PAGE.formatted(with, COLUMNS, body, SIGNALS, DEDUP_KEY, COLUMNS, where, DEDUP_KEY,
                preference, pageOrder, limit, resultOrder);
    }
}
