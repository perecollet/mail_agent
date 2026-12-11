package dev.perecollet.mailagent.mail.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import dev.perecollet.mailagent.TestcontainersConfiguration;
import dev.perecollet.mailagent.mail.application.port.out.EmailRow;
import dev.perecollet.mailagent.mail.domain.Direction;
import dev.perecollet.mailagent.mail.domain.PrivacyPolicy;
import dev.perecollet.mailagent.mail.domain.UnansweredCriteria;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** {@code findUnanswered}: sent emails that no inbound email answers. Seeded by direct SQL; example.* only. */
@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class JdbcEmailQueryRepositoryUnansweredIT {

    /** Protects one domain and one address (design D6); every fixture address is anonymized. */
    private static final PrivacyPolicy PRIVACY =
            new PrivacyPolicy(List.of("bank.example"), List.of("doctor@clinic.example"));

    private static final ZoneId MADRID = ZoneId.of("Europe/Madrid");
    private static final Instant NOW = Instant.parse("2026-03-15T10:00:00Z");

    @Autowired
    private JdbcClient jdbc;

    private EmailFixture fixture;
    private JdbcEmailQueryRepository repository;

    @BeforeEach
    void setUp() {
        fixture = new EmailFixture(jdbc);
        fixture.reset();
        repository = new JdbcEmailQueryRepository(jdbc, List.of("me@example.com", "Me.Alias@Example.com"), PRIVACY);
    }

    // --- helpers ---------------------------------------------------------------------------------------------

    /** A sent email from the user to alice, 3 days before NOW, with a Message-ID. */
    private EmailFixture.Email sent(String subject, String messageId) {
        return fixture.email(subject).outbound().from("me@example.com", null).to("alice@example.org")
                .messageId(messageId).at("2026-03-12T10:00:00Z");
    }

    private EmailFixture.Email reply(String subject, String parentId) {
        return fixture.email(subject).from("alice@example.org", null).to("me@example.com")
                .inReplyTo(parentId).at("2026-03-13T10:00:00Z");
    }

    private List<EmailRow> unanswered(UnansweredCriteria criteria) {
        return repository.findUnanswered(criteria, MADRID, NOW);
    }

    private List<String> subjects(UnansweredCriteria criteria) {
        return unanswered(criteria).stream().map(EmailRow::subject).toList();
    }

    private List<String> subjects() {
        return subjects(criteria(null, null, null, null, null, null));
    }

    private static UnansweredCriteria criteria(LocalDate since, LocalDate until, String account, String to,
            Integer minAgeHours, Integer limit) {
        return new UnansweredCriteria(since, until, account, to, minAgeHours, limit);
    }

    // --- replies ---------------------------------------------------------------------------------------------

    @Test
    void aSentEmailWithoutAReplyIsReturnedWithItsRowData() {
        long id = sent("question", "q@example.com").cc("carol@example.org").body("x".repeat(900)).insert();

        List<EmailRow> rows = unanswered(criteria(null, null, null, null, null, null));

        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.id()).isEqualTo(id);
            assertThat(row.direction()).isEqualTo(Direction.OUTBOUND);
            assertThat(row.to()).containsExactly("alice@example.org");
            assertThat(row.cc()).containsExactly("carol@example.org");
            assertThat(row.receivedAt()).isEqualTo(Instant.parse("2026-03-12T10:00:00Z"));
            assertThat(row.bodyStripped()).hasSize(500);
        });
    }

    @Test
    void aLaterInboundReplyViaInReplyToAnswersIt() {
        sent("question", "q@example.com").insert();
        reply("answer", "q@example.com").insert();

        assertThat(subjects()).isEmpty();
    }

    @Test
    void aLaterInboundReplyViaReferencesOnlyAnswersIt() {
        sent("question", "q@example.com").insert();
        fixture.email("answer").from("alice@example.org", null).to("me@example.com")
                .inReplyTo("other@example.com").references("q@example.com", "other@example.com")
                .at("2026-03-13T10:00:00Z").insert();

        assertThat(subjects()).isEmpty();
    }

    @Test
    void aReplyReceivedInAnotherAccountAnswersIt() {
        sent("question", "q@example.com").account("first").insert();
        reply("answer", "q@example.com").account("second").insert();

        assertThat(subjects()).isEmpty();
    }

    @Test
    void anInboundEmailReceivedBeforeTheSentOneDoesNotAnswerIt() {
        sent("question", "q@example.com").insert();
        reply("odd", "q@example.com").at("2026-03-11T10:00:00Z").insert();

        assertThat(subjects()).containsExactly("question");
    }

    @Test
    void aDeletedReplyDoesNotAnswerIt() {
        sent("question", "q@example.com").insert();
        reply("answer", "q@example.com").deleted().insert();

        assertThat(subjects()).containsExactly("question");
    }

    @Test
    void aFollowUpSentByTheUserDoesNotAnswerIt() {
        sent("question", "q@example.com").insert();
        sent("follow-up", "f@example.com").inReplyTo("q@example.com").at("2026-03-13T10:00:00Z").insert();

        assertThat(subjects()).containsExactly("follow-up", "question");
    }

    @Test
    void aDeletedSentEmailIsNotReturned() {
        sent("question", "q@example.com").deleted().insert();

        assertThat(subjects()).isEmpty();
    }

    @Test
    void inboundEmailsAreNeverReturned() {
        fixture.email("received").from("alice@example.org", null).messageId("r@example.com").insert();

        assertThat(subjects()).isEmpty();
    }

    // --- candidates ------------------------------------------------------------------------------------------

    @Test
    void anEmailSentOnlyToOwnAddressesIsNotReturned() {
        sent("note to self", "n1@example.com").to("me@example.com").insert();
        sent("note to alias", "n2@example.com").to("me.alias@example.com").insert();
        sent("note via cc", "n3@example.com").to("me@example.com").cc("me.alias@example.com").insert();

        assertThat(subjects()).isEmpty();
    }

    @Test
    void anEmailSentToSelfAndSomeoneElseIsReturned() {
        sent("shared", "s@example.com").to("me@example.com", "bob@example.org").insert();
        sent("shared via cc", "s2@example.com").to("me@example.com").cc("bob@example.org").insert();

        assertThat(subjects()).containsExactlyInAnyOrder("shared", "shared via cc");
    }

    @Test
    void anEmailWithoutAMessageIdIsNotReturned() {
        sent("no id", "ignored@example.com").noMessageId().insert();

        assertThat(subjects()).isEmpty();
    }

    // --- filters ---------------------------------------------------------------------------------------------

    @Test
    void sinceAndUntilAreLocalDayBoundsInTheGivenZone() {
        sent("before", "a@example.com").at("2026-02-28T22:59:59Z").insert();
        sent("first second", "b@example.com").at("2026-02-28T23:00:00Z").insert();
        sent("last second", "c@example.com").at("2026-03-01T22:59:59Z").insert();
        sent("next day", "d@example.com").at("2026-03-01T23:00:00Z").insert();
        LocalDate day = LocalDate.of(2026, 3, 1);

        assertThat(subjects(criteria(day, day, null, null, null, null)))
                .containsExactly("last second", "first second");
        assertThat(subjects(criteria(day, null, null, null, null, null)))
                .containsExactly("next day", "last second", "first second");
        assertThat(subjects(criteria(null, day, null, null, null, null)))
                .containsExactly("last second", "first second", "before");
    }

    @Test
    void minAgeHoursKeepsOnlyEmailsSentAtLeastThatLongAgo() {
        sent("two hours old", "a@example.com").at("2026-03-15T08:00:00Z").insert();

        assertThat(subjects(criteria(null, null, null, null, 3, null))).isEmpty();
        assertThat(subjects(criteria(null, null, null, null, 2, null))).containsExactly("two hours old");
        assertThat(subjects(criteria(null, null, null, null, 1, null))).containsExactly("two hours old");
        assertThat(subjects(criteria(null, null, null, null, 0, null))).containsExactly("two hours old");
        assertThat(subjects(criteria(null, null, null, null, null, null))).containsExactly("two hours old");
    }

    @Test
    void filtersByAccount() {
        sent("in first", "a@example.com").account("first").insert();
        sent("in second", "b@example.com").account("second").insert();

        assertThat(subjects(criteria(null, null, "second", null, null, null))).containsExactly("in second");
    }

    @Test
    void toMatchesAnExactAddressOrAFragmentOfToButNotCc() {
        sent("to bob", "a@example.com").to("bob@example.org").insert();
        sent("to bobby", "b@example.com").to("bobby@example.net").insert();
        sent("cc bob", "c@example.com").to("alice@example.org").cc("bob@example.org").insert();

        assertThat(subjects(criteria(null, null, null, "BOB@example.org", null, null))).containsExactly("to bob");
        assertThat(subjects(criteria(null, null, null, "bob", null, null)))
                .containsExactlyInAnyOrder("to bob", "to bobby");
        assertThat(subjects(criteria(null, null, null, "@example.net", null, null))).containsExactly("to bobby");
    }

    @Test
    void aToFilterLeavesProtectedEmailsOutButTheFixedQueryKeepsThem() {
        sent("to doctor", "a@example.com").to("doctor@clinic.example").cc("ext@example.org").insert();
        sent("to bank", "b@example.com").to("alerts@bank.example").insert();
        sent("to ext", "c@example.com").to("ext@example.org").insert();

        assertThat(subjects(criteria(null, null, null, "ext@example.org", null, null))).containsExactly("to ext");
        assertThat(subjects(criteria(null, null, null, "example", null, null))).containsExactly("to ext");
        assertThat(subjects(criteria(null, null, null, "bank", null, null))).isEmpty();
        assertThat(subjects()).containsExactlyInAnyOrder("to doctor", "to bank", "to ext");
    }

    // --- dedup, order, limit ---------------------------------------------------------------------------------

    @Test
    void theSameSentMessageInTwoFoldersOrAccountsIsReturnedOnceAsTheLowestId() {
        long first = sent("copy", "dup@example.com").account("first").folder("Sent").insert();
        sent("copy", "dup@example.com").account("first").folder("All Mail").insert();
        sent("copy", "dup@example.com").account("second").folder("Sent").insert();

        assertThat(unanswered(criteria(null, null, null, null, null, null))).extracting(EmailRow::id)
                .containsExactly(first);
    }

    @Test
    void theLimitKeepsTheNewestFirst() {
        for (int i = 1; i <= 12; i++) {
            sent("mail %02d".formatted(i), "m%d@example.com".formatted(i))
                    .at("2026-03-10T10:%02d:00Z".formatted(i)).insert();
        }

        assertThat(subjects(criteria(null, null, null, null, null, 5)))
                .containsExactly("mail 12", "mail 11", "mail 10", "mail 09", "mail 08");
        assertThat(subjects()).hasSize(10).startsWith("mail 12");
    }

    @Test
    void importanceSignalsArePopulated() {
        sent("question", "q@example.com").insert();

        assertThat(unanswered(criteria(null, null, null, null, null, null))).singleElement().satisfies(row -> {
            assertThat(row.directRecipient()).isFalse();
            assertThat(row.providerImportant()).isFalse();
        });
    }
}
