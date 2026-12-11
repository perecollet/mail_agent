package dev.perecollet.mailagent.mail.adapter.out.persistence;

import dev.perecollet.mailagent.mail.domain.PrivacyPolicy;
import java.util.List;
import java.util.Map;

/**
 * {@link PrivacyPolicy#isProtected(dev.perecollet.mailagent.mail.domain.Participants)} as SQL over {@code email e}
 * (design D6), so the queries that take model-chosen filters can leave protected emails out before any row
 * leaves Postgres. Same rule: an {@code INBOUND} email by its sender, an {@code OUTBOUND} one by any {@code To} or
 * {@code Cc} recipient; an address is protected when it is an excluded address, or its domain (after the last
 * {@code @}, without a trailing dot) is an excluded domain or a subdomain of one. The lists travel as parameters,
 * already normalized by the policy. Stored addresses are already lowercase and trimmed by the sync; the SQL trims
 * ASCII whitespace anyway, as {@code String.strip()} does.
 */
final class PrivacySql {

    /** True when {@code e} is protected. Binds {@code :protectedAddresses} and {@code :protectedDomains}. */
    static final String PROTECTED = """
            EXISTS (SELECT 1
                                        FROM unnest(CASE WHEN e.direction = 'OUTBOUND'
                                                         THEN e.to_addresses || e.cc_addresses
                                                         ELSE ARRAY[e.from_address] END) AS p(raw)
                                        CROSS JOIN LATERAL (SELECT lower(btrim(p.raw, E' \\t\\n\\u000B\\f\\r'))
                                                            AS address) n
                                        CROSS JOIN LATERAL (SELECT regexp_replace(
                                                substring(n.address FROM '@([^@]*)$'), '\\.$', '') AS domain) d
                                       WHERE n.address = ANY (CAST(:protectedAddresses AS text[]))
                                          OR EXISTS (SELECT 1 FROM unnest(CAST(:protectedDomains AS text[])) AS x(domain)
                                                      WHERE d.domain = x.domain
                                                         OR right(d.domain, length(x.domain) + 1) = '.' || x.domain))""";

    static final String NOT_PROTECTED = "NOT " + PROTECTED;

    private PrivacySql() {
    }

    /** Adds {@link #NOT_PROTECTED} and its parameters; nothing when the policy protects nothing. */
    static void excludeProtected(PrivacyPolicy privacy, List<String> filters, Map<String, Object> params) {
        if (privacy.isEmpty()) {
            return;
        }
        filters.add(NOT_PROTECTED);
        params(privacy, params);
    }

    /** Binds the normalized lists, for a query that uses {@link #PROTECTED} itself. */
    static void params(PrivacyPolicy privacy, Map<String, Object> params) {
        params.put("protectedAddresses", privacy.excludedAddresses().toArray(String[]::new));
        params.put("protectedDomains", privacy.excludedDomains().toArray(String[]::new));
    }
}
