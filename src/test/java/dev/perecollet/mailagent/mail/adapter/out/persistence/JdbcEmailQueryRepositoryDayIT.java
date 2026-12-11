package dev.perecollet.mailagent.mail.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import dev.perecollet.mailagent.TestcontainersConfiguration;
import dev.perecollet.mailagent.mail.application.port.out.EmailRow;
import dev.perecollet.mailagent.mail.application.service.MailQueryService;
import dev.perecollet.mailagent.mail.domain.DayDigest;
import dev.perecollet.mailagent.mail.domain.DayDigestCriteria;
import dev.perecollet.mailagent.mail.domain.Direction;
import dev.perecollet.mailagent.mail.domain.EmailSummary;
import dev.perecollet.mailagent.mail.domain.ImportancePolicy;
import dev.perecollet.mailagent.mail.domain.PrivacyPolicy;
import dev.perecollet.mailagent.mail.domain.ProtectedEmail;
import java.time.Clock;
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

/** {@code findDay}: every email of a local day, plus the digest built on top of it. example.* addresses only. */
@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class JdbcEmailQueryRepositoryDayIT {

    /** Protects one domain and one address (design D6); every fixture address is anonymized. */
    private static final PrivacyPolicy PRIVACY =
            new PrivacyPolicy(List.of("bank.example"), List.of("doctor@clinic.example"));

    private static final ZoneId MADRID = ZoneId.of("Europe/Madrid");
    private static final LocalDate DAY = LocalDate.of(2026, 3, 15);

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

    private List<String> day(LocalDate date) {
        return repository.findDay(date, null, MADRID).stream().map(EmailRow::subject).toList();
    }

    // --- 1. both directions, newest first ---------------------------------------------------------------------

    @Test
    void returnsEveryEmailOfTheDayInBothDirectionsNewestFirst() {
        fixture.email("morning").at("2026-03-15T07:00:00Z").insert();
        fixture.email("reply").outbound().from("me@example.com", null).to("alice@example.org")
                .at("2026-03-15T12:00:00Z").insert();
        fixture.email("evening").at("2026-03-15T18:00:00Z").insert();
        fixture.email("tie a").at("2026-03-15T09:00:00Z").insert();
        fixture.email("tie b").at("2026-03-15T09:00:00Z").insert();

        assertThat(day(DAY)).containsExactly("evening", "reply", "tie b", "tie a", "morning");
    }

    @Test
    void anEmptyDayReturnsAnEmptyList() {
        fixture.email("other day").at("2026-03-10T10:00:00Z").insert();

        assertThat(day(DAY)).isEmpty();
    }

    // --- 2. day bounds ---------------------------------------------------------------------------------------

    @Test
    void theDayIsTheLocalDayInTheGivenZone() {
        fixture.email("before").at("2026-03-14T22:59:59Z").insert();
        fixture.email("first second").at("2026-03-14T23:00:00Z").insert();
        fixture.email("last second").at("2026-03-15T22:59:59Z").insert();
        fixture.email("next day").at("2026-03-15T23:00:00Z").insert();

        assertThat(day(DAY)).containsExactly("last second", "first second");
        assertThat(repository.findDay(DAY, null, ZoneId.of("UTC"))).extracting(EmailRow::subject)
                .containsExactly("next day", "last second");
    }

    @Test
    void theSpringForwardDayLastsTwentyThreeHours() {
        fixture.email("before").at("2026-03-28T22:59:59Z").insert();
        fixture.email("start").at("2026-03-28T23:00:00Z").insert();
        fixture.email("end").at("2026-03-29T21:59:59Z").insert();
        fixture.email("next day").at("2026-03-29T22:00:00Z").insert();

        assertThat(day(LocalDate.of(2026, 3, 29))).containsExactly("end", "start");
    }

    @Test
    void theFallBackDayLastsTwentyFiveHours() {
        fixture.email("before").at("2026-10-24T21:59:59Z").insert();
        fixture.email("start").at("2026-10-24T22:00:00Z").insert();
        fixture.email("repeated hour").at("2026-10-25T01:30:00Z").insert();
        fixture.email("end").at("2026-10-25T22:59:59Z").insert();
        fixture.email("next day").at("2026-10-25T23:00:00Z").insert();

        assertThat(day(LocalDate.of(2026, 10, 25))).containsExactly("end", "repeated hour", "start");
    }

    // --- 3. deleted, 4. account ------------------------------------------------------------------------------

    @Test
    void deletedEmailsAreExcluded() {
        fixture.email("live").at("2026-03-15T10:00:00Z").insert();
        fixture.email("gone").at("2026-03-15T11:00:00Z").deleted().insert();

        assertThat(day(DAY)).containsExactly("live");
    }

    @Test
    void theAccountFilterRestrictsTheDayAndNullMeansAllAccounts() {
        fixture.email("in first").account("first").at("2026-03-15T10:00:00Z").insert();
        fixture.email("in second").account("second").at("2026-03-15T11:00:00Z").insert();

        assertThat(repository.findDay(DAY, "second", MADRID)).extracting(EmailRow::subject)
                .containsExactly("in second");
        assertThat(day(DAY)).containsExactly("in second", "in first");
    }

    // --- 5. dedup --------------------------------------------------------------------------------------------

    @Test
    void theSameMessageInTwoFoldersOrAccountsCountsOnce() {
        long first = fixture.email("copy").messageId("dup@example.com").account("first").folder("INBOX")
                .at("2026-03-15T10:00:00Z").insert();
        fixture.email("copy").messageId("dup@example.com").account("first").folder("Sent")
                .at("2026-03-15T10:00:00Z").insert();
        fixture.email("copy").messageId("dup@example.com").account("second")
                .at("2026-03-15T10:00:00Z").insert();

        assertThat(repository.findDay(DAY, null, MADRID)).extracting(EmailRow::id).containsExactly(first);
    }

    @Test
    void emailsWithoutMessageIdAreAllKept() {
        fixture.email("one").noMessageId().at("2026-03-15T10:00:00Z").insert();
        fixture.email("two").noMessageId().at("2026-03-15T11:00:00Z").insert();

        assertThat(day(DAY)).containsExactly("two", "one");
    }

    // --- 6. signals ------------------------------------------------------------------------------------------

    @Test
    void importanceSignalsArePopulated() {
        fixture.email("sent to alice").outbound().from("me@example.com", null).to("alice@example.org")
                .at("2026-03-14T10:00:00Z").insert();
        fixture.email("direct from alice").from("alice@example.org", null).to("me@example.com")
                .providerImportant().at("2026-03-15T10:00:00Z").insert();
        fixture.email("newsletter").from("news@example.net", null).to("someone@example.org")
                .listUnsubscribe().at("2026-03-15T11:00:00Z").insert();

        List<EmailRow> rows = repository.findDay(DAY, null, MADRID);

        EmailRow direct = rows.stream().filter(r -> r.subject().equals("direct from alice")).findFirst().orElseThrow();
        assertThat(direct.directRecipient()).isTrue();
        assertThat(direct.knownCorrespondent()).isTrue();
        assertThat(direct.providerImportant()).isTrue();
        EmailRow newsletter = rows.stream().filter(r -> r.subject().equals("newsletter")).findFirst().orElseThrow();
        assertThat(newsletter.directRecipient()).isFalse();
        assertThat(newsletter.knownCorrespondent()).isFalse();
        assertThat(newsletter.hasListUnsubscribe()).isTrue();
    }

    @Test
    void bodiesAreCutToFiveHundredCharacters() {
        fixture.email("long").body("x".repeat(900)).at("2026-03-15T10:00:00Z").insert();

        assertThat(repository.findDay(DAY, null, MADRID)).singleElement()
                .satisfies(row -> assertThat(row.bodyStripped()).hasSize(500));
    }

    // --- 8. no limit -----------------------------------------------------------------------------------------

    @Test
    void everyEmailOfABusyDayIsReturned() {
        for (int i = 0; i < 40; i++) {
            fixture.email("mail %02d".formatted(i)).at("2026-03-15T10:%02d:00Z".formatted(i)).insert();
        }

        assertThat(day(DAY)).hasSize(40).startsWith("mail 39").endsWith("mail 00");
    }

    // --- end to end: the digest over the real repository -------------------------------------------------------

    private DayDigest digest(Integer maxImportant) {
        MailQueryService service = new MailQueryService(repository,
                new PrivacyPolicy(List.of("bank.example"), List.of()), new ImportancePolicy(),
                Clock.fixed(Instant.parse("2026-03-16T09:00:00Z"), MADRID));
        return service.get(new DayDigestCriteria(DAY, null, maxImportant));
    }

    private void seedBusyDay() {
        fixture.email("flagged by friend").from("friend@example.org", "Friend").to("me@example.com")
                .providerImportant().at("2026-03-15T12:00:00Z").insert();
        fixture.email("older flagged").from("friend2@example.org", "Friend Two").to("me@example.com")
                .providerImportant().at("2026-03-15T09:00:00Z").insert();
        for (int i = 0; i < 3; i++) {
            fixture.email("offer %d".formatted(i)).from("news@example.net", "Shop").to("me@example.com")
                    .listUnsubscribe().at("2026-03-15T1%d:30:00Z".formatted(i)).insert();
        }
        fixture.email("hello").from("solo@example.org", null).to("me@example.com")
                .at("2026-03-15T14:00:00Z").insert();
        fixture.email("sent to alice").outbound().from("me@example.com", null).to("alice@example.org")
                .at("2026-03-15T15:00:00Z").insert();
        fixture.email("bank alert").from("alerts@bank.example", "Bank").to("me@example.com")
                .providerImportant().at("2026-03-15T16:00:00Z").insert();
        fixture.email("sent to bank").outbound().from("me@example.com", null).to("support@bank.example")
                .at("2026-03-15T17:00:00Z").insert();
        fixture.email("yesterday").at("2026-03-14T10:00:00Z").insert();
    }

    @Test
    void theDigestOverTheRealRepositoryCountsEverythingAndNeverGroupsProtectedEmails() {
        seedBusyDay();

        DayDigest digest = digest(null);

        assertThat(digest.totals().received()).isEqualTo(7);
        assertThat(digest.totals().sent()).isEqualTo(2);
        assertThat(digest.totals().important()).isEqualTo(2);
        assertThat(digest.totals().protectedCount()).isEqualTo(2);
        assertThat(digest.important()).extracting(v -> ((EmailSummary) v).subject())
                .containsExactly("flagged by friend", "older flagged");
        assertThat(digest.protectedEmails()).hasSize(2).allMatch(p -> p instanceof ProtectedEmail);
        assertThat(digest.others()).hasSize(2);
        assertThat(digest.others().get(0).count()).isEqualTo(3);
        assertThat(digest.others().get(0).sender()).containsIgnoringCase("news@example.net");
        assertThat(digest.others().get(1).count()).isEqualTo(1);
        assertThat(digest.others()).noneMatch(g -> g.sender().contains("bank.example"));
    }

    @Test
    void theDigestKeepsTheNewestImportantEmailsButCountsThemAll() {
        seedBusyDay();

        DayDigest digest = digest(1);

        assertThat(digest.important()).extracting(v -> ((EmailSummary) v).subject())
                .containsExactly("flagged by friend");
        assertThat(digest.totals().important()).isEqualTo(2);
    }
}
