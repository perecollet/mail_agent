package dev.perecollet.mailagent.mail.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import dev.perecollet.mailagent.mail.domain.Direction;
import dev.perecollet.mailagent.mail.domain.PrivacyPolicy;
import dev.perecollet.mailagent.mail.domain.SearchCriteria;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SearchSqlTest {

    private static final ZoneId MADRID = ZoneId.of("Europe/Madrid");
    private static final List<String> OWN = List.of("me@example.com");
    private static final PrivacyPolicy NO_PRIVACY = new PrivacyPolicy(List.of(), List.of());
    private static final PrivacyPolicy PRIVACY =
            new PrivacyPolicy(List.of("bank.example"), List.of("doctor@clinic.example"));

    @Test
    void withoutFiltersOnlyDeletedRowsAreExcluded() {
        SearchSql query =
                SearchSql.of(criteria(null, null, null, null, null, null, false, false), MADRID, OWN, NO_PRIVACY);

        assertThat(where(query)).isEqualTo(SqlFilters.NOT_DELETED);
        assertThat(where(query)).doesNotContain(SqlFilters.ACCOUNT, SearchSql.DIRECTION, SearchSql.FROM, SearchSql.SUBJECT,
                        SearchSql.TEXT, SqlFilters.TO_EXACT, SqlFilters.TO_FRAGMENT, SqlFilters.SINCE, SqlFilters.UNTIL,
                        SearchSql.UNREAD, SearchSql.HAS_ATTACHMENTS);
        assertThat(query.params()).containsOnlyKeys("own", "limit").containsEntry("limit", 10);
    }

    @Test
    void hasAttachmentsFalseKeepsOnlyEmailsWithoutAttachments() {
        SearchSql query = SearchSql.of(new SearchCriteria(null, "ana", null, null, null, null, null, null, false,
                false, null), MADRID, OWN, NO_PRIVACY);

        assertThat(where(query)).contains(SearchSql.NO_ATTACHMENTS);
    }

    @Test
    void userTextTravelsOnlyAsParameters() {
        String hostile = "x'); DROP TABLE email; --";
        SearchSql query = SearchSql.of(
                criteria(hostile, hostile, hostile, hostile, null, null, false, false), MADRID, OWN, NO_PRIVACY);

        assertThat(query.sql()).doesNotContain("DROP TABLE");
        assertThat(query.params()).containsEntry("text", hostile).containsKeys("fromPattern", "subjectPattern",
                "toPattern");
    }

    @Test
    void everyFilterAddsItsFragment() {
        SearchSql query = SearchSql.of(new SearchCriteria("gmail", "ana", "me@example.com", "invoice", "power",
                Direction.INBOUND, LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 1), true, true, 5),
                MADRID, OWN, NO_PRIVACY);

        assertThat(query.sql()).contains(SqlFilters.ACCOUNT, SearchSql.DIRECTION, SearchSql.FROM, SearchSql.SUBJECT,
                SearchSql.TEXT, SqlFilters.TO_EXACT, SqlFilters.SINCE, SqlFilters.UNTIL, SearchSql.UNREAD,
                SearchSql.HAS_ATTACHMENTS);
        assertThat(query.params())
                .containsEntry("direction", "INBOUND")
                .containsEntry("limit", 5)
                .containsEntry("since", OffsetDateTime.of(2026, 2, 28, 23, 0, 0, 0, ZoneOffset.UTC))
                .containsEntry("untilExclusive", OffsetDateTime.of(2026, 3, 1, 23, 0, 0, 0, ZoneOffset.UTC));
    }

    @Test
    void untilIsTheStartOfTheNextLocalDayAcrossDaylightSaving() {
        SearchSql query = SearchSql.of(criteria(null, null, null, null,
                LocalDate.of(2026, 3, 29), LocalDate.of(2026, 3, 29), false, false), MADRID, OWN, NO_PRIVACY);

        assertThat(query.params())
                .containsEntry("since", OffsetDateTime.of(2026, 3, 28, 23, 0, 0, 0, ZoneOffset.UTC))
                .containsEntry("untilExclusive", OffsetDateTime.of(2026, 3, 29, 22, 0, 0, 0, ZoneOffset.UTC));
    }

    @Test
    void accountAndDatesAloneKeepProtectedEmails() {
        SearchSql query = SearchSql.of(new SearchCriteria("gmail", null, null, null, null, null,
                LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 2), false, null, null), MADRID, OWN, PRIVACY);

        assertThat(query.sql()).doesNotContain(PrivacySql.NOT_PROTECTED);
        assertThat(query.params()).doesNotContainKeys("protectedAddresses", "protectedDomains");
    }

    @ParameterizedTest
    @CsvSource({"from", "to", "subject", "text", "direction", "unread", "attachments", "noAttachments"})
    void anyOtherFilterLeavesProtectedEmailsOut(String filter) {
        SearchCriteria criteria = new SearchCriteria(null,
                filter.equals("from") ? "x" : null,
                filter.equals("to") ? "x" : null,
                filter.equals("subject") ? "x" : null,
                filter.equals("text") ? "x" : null,
                filter.equals("direction") ? Direction.OUTBOUND : null,
                null, null,
                filter.equals("unread"),
                filter.equals("attachments") ? Boolean.TRUE : filter.equals("noAttachments") ? Boolean.FALSE : null,
                null);

        SearchSql query = SearchSql.of(criteria, MADRID, OWN, PRIVACY);

        assertThat(where(query)).contains(PrivacySql.NOT_PROTECTED);
        assertThat(query.params())
                .containsEntry("protectedAddresses", new String[] {"doctor@clinic.example"})
                .containsEntry("protectedDomains", new String[] {"bank.example"});
    }

    @Test
    void anEmptyPolicyAddsNoPrivacyFilter() {
        SearchSql query = SearchSql.of(criteria("x", null, null, null, null, null, false, false), MADRID, OWN,
                NO_PRIVACY);

        assertThat(query.sql()).doesNotContain(PrivacySql.NOT_PROTECTED);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "100%      | %100\\%%",
            "a_b       | %a\\_b%",
            "back\\sl  | %back\\\\sl%",
            "plain     | %plain%",
    })
    void likeWildcardsAreTakenLiterally(String value, String expected) {
        assertThat(SqlFilters.containsPattern(value)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
            "Me@Example.com, true",
            "example.com,    false",
            "'me @x.com',    false",
            "me,             false",
            "@bank.example,  false",
            "user@,          false",
            "a@b@example.com, false",
            "@,              false",
    })
    void aWholeAddressIsMatchedExactlyAndAnythingElseAsAFragment(String value, boolean address) {
        assertThat(SqlFilters.isAddress(value)).isEqualTo(address);
    }

    @Test
    void anExactRecipientIsLowercased() {
        SearchSql query = SearchSql.of(criteria(null, null, "Me@Example.COM", null, null, null, false, false),
                MADRID, OWN, NO_PRIVACY);

        assertThat(query.sql()).contains(SqlFilters.TO_EXACT).doesNotContain(SqlFilters.TO_FRAGMENT);
        assertThat(query.params()).containsEntry("toExact", "me@example.com");
    }

    /** The filter clause of the dedup subquery: the select list also names some filtered columns. */
    private static String where(SearchSql query) {
        String sql = query.sql();
        int start = sql.indexOf("WHERE ", sql.indexOf("FROM email e")) + "WHERE ".length();
        return sql.substring(start, sql.indexOf("ORDER BY e.message_id", start)).strip();
    }

    private static SearchCriteria criteria(String text, String from, String to, String subject, LocalDate since,
            LocalDate until, boolean unreadOnly, boolean hasAttachments) {
        return new SearchCriteria(null, from, to, subject, text, null, since, until, unreadOnly,
                hasAttachments ? Boolean.TRUE : null,
                null);
    }
}
