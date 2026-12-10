package dev.perecollet.mailagent.mail.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CriteriaTest {

    private static SearchCriteria search(String account, String from, Integer limit, LocalDate since,
            LocalDate until) {
        return new SearchCriteria(account, from, null, null, null, null, since, until, false, null, limit);
    }

    @Test
    void searchHasAttachmentsIsTriState() {
        assertThat(search(null, null, null, null, null).hasAttachments()).isNull();
    }

    @Test
    void searchLimitDefaultsToTen() {
        assertThat(search(null, null, null, null, null).limit()).isEqualTo(10);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 10, 25})
    void searchAcceptsLimitsInRange(int limit) {
        assertThat(search(null, null, limit, null, null).limit()).isEqualTo(limit);
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 26, 1000})
    void searchRejectsLimitsOutOfRange(int limit) {
        assertThatThrownBy(() -> search(null, null, limit, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void searchRejectsSinceAfterUntil() {
        assertThatThrownBy(() -> search(null, null, null, LocalDate.of(2026, 3, 10), LocalDate.of(2026, 3, 9)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void searchAcceptsSinceEqualToUntil() {
        LocalDate day = LocalDate.of(2026, 3, 10);

        SearchCriteria criteria = search(null, null, null, day, day);

        assertThat(criteria.since()).isEqualTo(day);
        assertThat(criteria.until()).isEqualTo(day);
    }

    @Test
    void searchNormalizesBlanksToNullAndTrims() {
        SearchCriteria criteria = new SearchCriteria("  ", " alice@friend.example ", "", "\t", " invoice ",
                null, null, null, false, false, null);

        assertThat(criteria.account()).isNull();
        assertThat(criteria.from()).isEqualTo("alice@friend.example");
        assertThat(criteria.to()).isNull();
        assertThat(criteria.subject()).isNull();
        assertThat(criteria.text()).isEqualTo("invoice");
    }

    @Test
    void unansweredNormalizesAndDefaultsLimit() {
        UnansweredCriteria criteria = new UnansweredCriteria(null, null, " ", " bob@friend.example ", null, null);

        assertThat(criteria.account()).isNull();
        assertThat(criteria.to()).isEqualTo("bob@friend.example");
        assertThat(criteria.since()).isNull();
        assertThat(criteria.limit()).isEqualTo(10);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 26})
    void unansweredRejectsLimitsOutOfRange(int limit) {
        assertThatThrownBy(() -> new UnansweredCriteria(null, null, null, null, null, limit))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unansweredRejectsNegativeMinAge() {
        assertThatThrownBy(() -> new UnansweredCriteria(null, null, null, null, -1, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unansweredRejectsSinceAfterUntil() {
        assertThatThrownBy(() -> new UnansweredCriteria(
                LocalDate.of(2026, 3, 10), LocalDate.of(2026, 3, 9), null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void digestRequiresADateAndDefaultsMaxImportantToTen() {
        assertThatThrownBy(() -> new DayDigestCriteria(null, null, null)).isInstanceOf(NullPointerException.class);

        DayDigestCriteria criteria = new DayDigestCriteria(LocalDate.of(2026, 3, 10), " ", null);

        assertThat(criteria.account()).isNull();
        assertThat(criteria.maxImportant()).isEqualTo(10);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 26})
    void digestRejectsMaxImportantOutOfRange(int max) {
        assertThatThrownBy(() -> new DayDigestCriteria(LocalDate.of(2026, 3, 10), null, max))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
