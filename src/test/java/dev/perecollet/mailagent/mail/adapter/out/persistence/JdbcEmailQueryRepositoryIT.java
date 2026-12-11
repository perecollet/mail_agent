package dev.perecollet.mailagent.mail.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.perecollet.mailagent.TestcontainersConfiguration;
import dev.perecollet.mailagent.mail.application.port.out.EmailRow;
import dev.perecollet.mailagent.mail.domain.Direction;
import dev.perecollet.mailagent.mail.domain.Participants;
import dev.perecollet.mailagent.mail.domain.PrivacyPolicy;
import dev.perecollet.mailagent.mail.domain.SearchCriteria;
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

/** Seeds by direct SQL (see {@link EmailFixture}); every address is anonymized. */
@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class JdbcEmailQueryRepositoryIT {

    /** Protects one domain and one address (design D6); every fixture address is anonymized. */
    private static final PrivacyPolicy PRIVACY =
            new PrivacyPolicy(List.of("bank.example"), List.of("doctor@clinic.example"));

    private static final ZoneId MADRID = ZoneId.of("Europe/Madrid");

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

    /** Criteria builder: only what a test sets is filtered. */
    private static final class Crit {
        String account;
        String from;
        String to;
        String subject;
        String text;
        Direction direction;
        LocalDate since;
        LocalDate until;
        boolean unreadOnly;
        Boolean hasAttachments;
        Integer limit;

        SearchCriteria build() {
            return new SearchCriteria(account, from, to, subject, text, direction, since, until, unreadOnly,
                    hasAttachments, limit);
        }
    }

    private static Crit crit() {
        return new Crit();
    }

    private List<EmailRow> search(Crit crit) {
        return repository.search(crit.build(), MADRID);
    }

    private List<String> subjects(Crit crit) {
        return search(crit).stream().map(EmailRow::subject).toList();
    }

    private List<String> subjects(Crit crit, ZoneId zone) {
        return repository.search(crit.build(), zone).stream().map(EmailRow::subject).toList();
    }

    private Crit from(String value) {
        Crit c = crit();
        c.from = value;
        return c;
    }

    private Crit subject(String value) {
        Crit c = crit();
        c.subject = value;
        return c;
    }

    private Crit to(String value) {
        Crit c = crit();
        c.to = value;
        return c;
    }

    private Crit text(String value) {
        Crit c = crit();
        c.text = value;
        return c;
    }

    private Crit between(String since, String until) {
        Crit c = crit();
        c.since = since == null ? null : LocalDate.parse(since);
        c.until = until == null ? null : LocalDate.parse(until);
        return c;
    }

    private EmailRow single(Crit crit) {
        List<EmailRow> rows = search(crit);
        assertThat(rows).hasSize(1);
        return rows.get(0);
    }

    // --- 1. order, deletion ----------------------------------------------------------------------------------

    @Test
    void returnsLiveEmailsNewestFirstBreakingTiesByIdDescending() {
        fixture.email("oldest").at("2026-03-10T09:00:00Z").insert();
        fixture.email("tie first").at("2026-03-10T11:00:00Z").insert();
        fixture.email("tie second").at("2026-03-10T11:00:00Z").insert();
        fixture.email("deleted").at("2026-03-10T12:00:00Z").deleted().insert();

        assertThat(subjects(crit())).containsExactly("tie second", "tie first", "oldest");
    }

    @Test
    void anEmptyIndexReturnsNothing() {
        assertThat(search(crit())).isEmpty();
    }

    // --- 2. account ------------------------------------------------------------------------------------------

    @Test
    void filtersByAccount() {
        fixture.email("in first").account("first").insert();
        fixture.email("in second").account("second").insert();
        Crit c = crit();
        c.account = "second";

        assertThat(subjects(c)).containsExactly("in second");
    }

    // --- 3. from ---------------------------------------------------------------------------------------------

    @Test
    void fromMatchesNameOrAddressIgnoringCaseAndAccents() {
        fixture.email("by name").from("p1@example.org", "José Pérez").insert();
        fixture.email("other").from("p2@example.org", "Someone Else").insert();

        assertThat(subjects(from("jose"))).containsExactly("by name");
        assertThat(subjects(from("PÉREZ"))).containsExactly("by name");
        assertThat(subjects(from("p1@EXAMPLE"))).containsExactly("by name");
    }

    @Test
    void fromAccentInTheDataMatchesAnUnaccentedSearch() {
        fixture.email("accented").from("p1@example.org", "Zoë Müller").insert();

        assertThat(subjects(from("zoe muller"))).containsExactly("accented");
    }

    @Test
    void fromTreatsLikeWildcardsAsLiteralText() {
        fixture.email("percent").from("p1@example.org", "100% Real").insert();
        fixture.email("thousand").from("p2@example.org", "1000 Real").insert();
        fixture.email("underscore").from("p3@example.org", "a_b").insert();
        fixture.email("letter").from("p4@example.org", "axb").insert();

        assertThat(subjects(from("100%"))).containsExactly("percent");
        assertThat(subjects(from("a_b"))).containsExactly("underscore");
    }

    // --- 4. subject ------------------------------------------------------------------------------------------

    @Test
    void subjectMatchesASubstringIgnoringCaseAndAccents() {
        fixture.email("Café menu of the week").insert();
        fixture.email("Unrelated").insert();

        assertThat(subjects(subject("cafe"))).containsExactly("Café menu of the week");
        assertThat(subjects(subject("CAFÉ MENU"))).containsExactly("Café menu of the week");
    }

    @Test
    void subjectTreatsLikeWildcardsAsLiteralText() {
        fixture.email("Invoice 100% paid").insert();
        fixture.email("Invoice 1000 paid").insert();
        fixture.email("Ref a_b").insert();
        fixture.email("Ref axb").insert();

        assertThat(subjects(subject("100%"))).containsExactly("Invoice 100% paid");
        assertThat(subjects(subject("a_b"))).containsExactly("Ref a_b");
        assertThat(subjects(subject("\\"))).isEmpty();
    }

    // --- 5. to -----------------------------------------------------------------------------------------------

    @Test
    void toWithAFullAddressMatchesExactlyIgnoringCase() {
        fixture.email("to bob").to("bob@example.org").insert();
        fixture.email("to many").to("alice@example.org", "bob@example.org").insert();
        fixture.email("to bobby").to("bobby@example.org").insert();

        assertThat(subjects(to("BOB@Example.org"))).containsExactlyInAnyOrder("to bob", "to many");
    }

    @Test
    void toWithAFragmentMatchesAnyRecipientContainingIt() {
        fixture.email("to bob").to("bob@example.org").insert();
        fixture.email("to many").to("alice@example.org", "bobby@example.net").insert();
        fixture.email("to carol").to("carol@example.org").insert();

        assertThat(subjects(to("ob"))).containsExactlyInAnyOrder("to bob", "to many");
    }

    @Test
    void toWithADomainFragmentMatchesEveryRecipientOfThatDomain() {
        fixture.email("to org").to("bob@example.org").insert();
        fixture.email("to many").to("alice@example.net", "carol@example.org").insert();
        fixture.email("to net").to("dave@example.net").insert();

        assertThat(subjects(to("@example.org"))).containsExactlyInAnyOrder("to org", "to many");
    }

    @Test
    void toDoesNotLookAtCc() {
        fixture.email("cc only").to("alice@example.org").cc("bob@example.org").insert();

        assertThat(subjects(to("bob@example.org"))).isEmpty();
        assertThat(subjects(to("bob"))).isEmpty();
    }

    // --- 6. text ---------------------------------------------------------------------------------------------

    @Test
    void textSearchesSubjectBodyAndAttachmentText() {
        fixture.email("quarterly report").body("nothing special").insert();
        fixture.email("hello").body("the budget was approved").insert();
        fixture.email("scan").body("see attached").attachmentText("electricity contract").insert();
        fixture.email("noise").body("irrelevant").insert();

        assertThat(subjects(text("quarterly"))).containsExactly("quarterly report");
        assertThat(subjects(text("budget"))).containsExactly("hello");
        assertThat(subjects(text("electricity"))).containsExactly("scan");
    }

    @Test
    void textIgnoresAccentsInQueryAndData() {
        fixture.email("energía").body("factura de luz").insert();
        fixture.email("plain").body("factura de energia solar").insert();

        assertThat(subjects(text("energia"))).containsExactlyInAnyOrder("energía", "plain");
        assertThat(subjects(text("energía"))).containsExactlyInAnyOrder("energía", "plain");
    }

    @Test
    void textSupportsWebsearchPhrasesExclusionsAndOr() {
        fixture.email("adjacent").body("the electricity bill is due").insert();
        fixture.email("apart").body("the bill for electricity is due").insert();
        fixture.email("alpha only").body("alpha").insert();
        fixture.email("beta only").body("beta").insert();

        assertThat(subjects(text("\"electricity bill\""))).containsExactly("adjacent");
        assertThat(subjects(text("bill -apart"))).containsExactly("adjacent");
        assertThat(subjects(text("electricity -\"electricity bill\""))).containsExactly("apart");
        assertThat(subjects(text("alpha OR beta"))).containsExactlyInAnyOrder("alpha only", "beta only");
    }

    @Test
    void textMadeOnlyOfPunctuationReturnsNothingInsteadOfFailing() {
        fixture.email("anything").insert();

        assertThat(subjects(text("!!!"))).isEmpty();
        assertThat(subjects(text("---"))).isEmpty();
    }

    @Test
    void textCombinesWithOtherFiltersUsingAnd() {
        fixture.email("budget from alice").from("alice@example.org", "Alice").insert();
        fixture.email("budget from bob").from("bob@example.org", "Bob").insert();
        Crit c = text("budget");
        c.from = "alice";

        assertThat(subjects(c)).containsExactly("budget from alice");
    }

    // --- 7. direction ----------------------------------------------------------------------------------------

    @Test
    void filtersByDirection() {
        fixture.email("received").insert();
        fixture.email("sent").outbound().insert();
        Crit c = crit();
        c.direction = Direction.OUTBOUND;
        assertThat(subjects(c)).containsExactly("sent");
        c.direction = Direction.INBOUND;
        assertThat(subjects(c)).containsExactly("received");
    }

    // --- 8. dates --------------------------------------------------------------------------------------------

    private void seedBoundaries() {
        fixture.email("before").at("2026-02-28T22:59:59Z").insert();
        fixture.email("first second of 03-01").at("2026-02-28T23:00:00Z").insert();
        fixture.email("last second of 03-01").at("2026-03-01T22:59:59Z").insert();
        fixture.email("first second of 03-02").at("2026-03-01T23:00:00Z").insert();
    }

    @Test
    void sinceIsInclusiveAtLocalMidnight() {
        seedBoundaries();

        assertThat(subjects(between("2026-03-01", null)))
                .containsExactly("first second of 03-02", "last second of 03-01", "first second of 03-01");
    }

    @Test
    void untilIncludesTheWholeLocalDayAndNothingAfter() {
        seedBoundaries();

        assertThat(subjects(between(null, "2026-03-01")))
                .containsExactly("last second of 03-01", "first second of 03-01", "before");
    }

    @Test
    void sinceEqualToUntilIsOneLocalDay() {
        seedBoundaries();

        assertThat(subjects(between("2026-03-01", "2026-03-01")))
                .containsExactly("last second of 03-01", "first second of 03-01");
    }

    @Test
    void aDayWithADaylightSavingChangeLastsTwentyThreeHours() {
        fixture.email("last of 03-29").at("2026-03-29T21:59:59Z").insert();
        fixture.email("first of 03-30").at("2026-03-29T22:00:00Z").insert();
        fixture.email("first of 03-29").at("2026-03-28T23:00:00Z").insert();

        assertThat(subjects(between("2026-03-29", "2026-03-29")))
                .containsExactly("last of 03-29", "first of 03-29");
        assertThat(subjects(between("2026-03-30", "2026-03-30"))).containsExactly("first of 03-30");
    }

    @Test
    void theZoneChangesWhichEmailsFallInADay() {
        seedBoundaries();
        Crit c = between("2026-03-01", "2026-03-01");

        assertThat(subjects(c, MADRID)).containsExactly("last second of 03-01", "first second of 03-01");
        assertThat(subjects(c, ZoneId.of("UTC"))).containsExactly("first second of 03-02", "last second of 03-01");
    }

    // --- 9. flags --------------------------------------------------------------------------------------------

    @Test
    void unreadOnlyAndHasAttachmentsFilterOnlyWhenTrue() {
        fixture.email("unread plain").insert();
        fixture.email("read plain").seen().insert();
        fixture.email("unread with file").withAttachments().insert();
        fixture.email("read with file").seen().withAttachments().insert();

        assertThat(subjects(crit())).hasSize(4);

        Crit unread = crit();
        unread.unreadOnly = true;
        assertThat(subjects(unread)).containsExactlyInAnyOrder("unread plain", "unread with file");

        Crit files = crit();
        files.hasAttachments = true;
        assertThat(subjects(files)).containsExactlyInAnyOrder("unread with file", "read with file");

        files.unreadOnly = true;
        assertThat(subjects(files)).containsExactly("unread with file");

        Crit noFiles = crit();
        noFiles.hasAttachments = false;
        assertThat(subjects(noFiles)).containsExactlyInAnyOrder("unread plain", "read plain");
    }

    // --- 10. de-duplication (design D5) ----------------------------------------------------------------------

    @Test
    void theSameMessageInTwoFoldersIsReturnedOnceKeepingTheFirstIngestedCopy() {
        long first = fixture.email("shared").messageId("shared@example.com").folder("INBOX").insert();
        fixture.email("shared").messageId("shared@example.com").folder("Sent").insert();

        assertThat(search(crit())).extracting(EmailRow::id).containsExactly(first);
    }

    @Test
    void anAccountFilterPicksThatAccountsCopy() {
        fixture.email("shared").messageId("shared@example.com").account("first").insert();
        long second = fixture.email("shared").messageId("shared@example.com").account("second").insert();
        Crit c = crit();
        c.account = "second";

        assertThat(search(c)).extracting(EmailRow::id).containsExactly(second);
    }

    @Test
    void emailsWithoutMessageIdNeverCollapse() {
        fixture.email("one").noMessageId().insert();
        fixture.email("two").noMessageId().insert();
        fixture.email("three").noMessageId().insert();

        assertThat(subjects(crit())).containsExactlyInAnyOrder("one", "two", "three");
    }

    @Test
    void aDeletedCopyDoesNotHideALiveOne() {
        fixture.email("shared").messageId("shared@example.com").folder("INBOX").deleted().insert();
        long live = fixture.email("shared").messageId("shared@example.com").folder("Sent").insert();

        assertThat(search(crit())).extracting(EmailRow::id).containsExactly(live);
    }

    // --- 11. limit -------------------------------------------------------------------------------------------

    private void seedThirty() {
        for (int i = 1; i <= 30; i++) {
            fixture.email("mail %02d".formatted(i)).at("2026-03-10T10:%02d:00Z".formatted(i)).insert();
        }
    }

    @Test
    void theLimitCapsTheResultKeepingTheNewest() {
        seedThirty();

        Crit max = crit();
        max.limit = 25;
        assertThat(subjects(max)).hasSize(25).startsWith("mail 30").endsWith("mail 06");

        Crit one = crit();
        one.limit = 1;
        assertThat(subjects(one)).containsExactly("mail 30");
    }

    @Test
    void withoutALimitTenAreReturned() {
        seedThirty();

        assertThat(subjects(crit())).hasSize(10).startsWith("mail 30");
    }

    // --- 12. importance signals ------------------------------------------------------------------------------

    @Test
    void directRecipientLooksAtToOnlyAndIgnoresCase() {
        fixture.email("direct").to("me@example.com").insert();
        fixture.email("alias").to("someone@example.org", "me.alias@example.com").insert();
        fixture.email("cc").to("someone@example.org").cc("me@example.com").insert();
        fixture.email("stranger").to("someone@example.org").insert();

        assertThat(single(subject("direct")).directRecipient()).isTrue();
        assertThat(single(subject("alias")).directRecipient()).isTrue();
        assertThat(single(subject("cc")).directRecipient()).isFalse();
        assertThat(single(subject("stranger")).directRecipient()).isFalse();
    }

    @Test
    void knownCorrespondentNeedsALiveSentEmailWithTheSenderInTo() {
        fixture.email("from alice").from("alice@example.org", null).insert();
        fixture.email("sent to alice").outbound().from("me@example.com", null).to("alice@example.org").insert();

        fixture.email("from bob").from("bob@example.org", null).insert();
        fixture.email("cc to bob").outbound().from("me@example.com", null).to("other@example.org")
                .cc("bob@example.org").insert();

        fixture.email("from carol").from("carol@example.org", null).insert();
        fixture.email("deleted to carol").outbound().from("me@example.com", null).to("carol@example.org")
                .deleted().insert();

        fixture.email("from dave").from("dave@example.org", null).insert();

        fixture.email("nobody").from(null, null).insert();

        assertThat(single(subject("from alice")).knownCorrespondent()).isTrue();
        assertThat(single(subject("from bob")).knownCorrespondent()).isFalse();
        assertThat(single(subject("from carol")).knownCorrespondent()).isFalse();
        assertThat(single(subject("from dave")).knownCorrespondent()).isFalse();
        assertThat(single(subject("nobody")).knownCorrespondent()).isFalse();
    }

    @Test
    void anInboundEmailDoesNotMakeItsSenderAKnownCorrespondent() {
        fixture.email("first").from("alice@example.org", null).insert();
        fixture.email("second").from("alice@example.org", null).insert();

        assertThat(single(subject("first")).knownCorrespondent()).isFalse();
    }

    @Test
    void providerImportantAndListUnsubscribePassThrough() {
        fixture.email("flagged").providerImportant().listUnsubscribe().insert();
        fixture.email("plain").insert();

        EmailRow flagged = single(subject("flagged"));
        assertThat(flagged.providerImportant()).isTrue();
        assertThat(flagged.hasListUnsubscribe()).isTrue();
        EmailRow plain = single(subject("plain"));
        assertThat(plain.providerImportant()).isFalse();
        assertThat(plain.hasListUnsubscribe()).isFalse();
    }

    // --- 13. row mapping -------------------------------------------------------------------------------------

    @Test
    void mapsEveryColumnOfTheRow() {
        long id = fixture.email("mapped").account("work").from("alice@example.org", "Alice Example")
                .to("me@example.com", "bob@example.org").cc("carol@example.org")
                .at("2026-03-10T09:15:07Z").seen().withAttachments().bodyTruncated()
                .body("x".repeat(900)).insert();

        EmailRow row = single(subject("mapped"));

        assertThat(row.id()).isEqualTo(id);
        assertThat(row.account()).isEqualTo("work");
        assertThat(row.direction()).isEqualTo(Direction.INBOUND);
        assertThat(row.fromAddress()).isEqualTo("alice@example.org");
        assertThat(row.fromName()).isEqualTo("Alice Example");
        assertThat(row.to()).containsExactly("me@example.com", "bob@example.org");
        assertThat(row.cc()).containsExactly("carol@example.org");
        assertThat(row.subject()).isEqualTo("mapped");
        assertThat(row.receivedAt()).isEqualTo(Instant.parse("2026-03-10T09:15:07Z"));
        assertThat(row.seen()).isTrue();
        assertThat(row.hasAttachments()).isTrue();
        assertThat(row.bodyTruncated()).isTrue();
        assertThat(row.bodyStripped()).hasSize(500);
    }

    @Test
    void mapsAMissingSenderAndBodyAsNull() {
        fixture.email("anonymous").from(null, null).body(null).insert();

        EmailRow row = single(subject("anonymous"));

        assertThat(row.fromAddress()).isNull();
        assertThat(row.fromName()).isNull();
        assertThat(row.bodyStripped()).isNull();
        assertThat(row.cc()).isEmpty();
    }

    // --- 14. injection ---------------------------------------------------------------------------------------

    @Test
    void userTextIsNeverExecuted() {
        fixture.email("survivor").insert();
        String attack = "'; DROP TABLE email; --";
        Crit c = crit();
        c.from = attack;
        c.to = attack;
        c.subject = attack;
        c.text = attack;
        c.account = attack;

        assertThat(search(c)).isEmpty();
        assertThat(subjects(from(attack))).isEmpty();
        assertThat(subjects(to(attack))).isEmpty();
        assertThat(subjects(subject(attack))).isEmpty();
        assertThat(subjects(text(attack))).isEmpty();
        assertThat(subjects(crit())).containsExactly("survivor");
    }

    // --- 15. protected emails (design D6): never a search oracle -----------------------------------------------

    /** A protected inbound email and an ordinary one carrying the same term everywhere. */
    private void seedProtectedAndNormal() {
        fixture.email("diagnosis results").from("alerts@bank.example", "Bank Alerts").to("me@example.com")
                .body("your diagnosis is ready").attachmentText("diagnosis report").withAttachments()
                .at("2026-03-10T10:00:00Z").insert();
        fixture.email("diagnosis follow-up").from("friend@example.org", "Bank Friend").to("me@example.com")
                .body("about the diagnosis").attachmentText("diagnosis notes").withAttachments()
                .at("2026-03-10T11:00:00Z").insert();
    }

    @Test
    void aProtectedEmailNeverMatchesATextOrSubjectFilter() {
        seedProtectedAndNormal();

        assertThat(subjects(text("diagnosis"))).containsExactly("diagnosis follow-up");
        assertThat(subjects(subject("diagnosis"))).containsExactly("diagnosis follow-up");
    }

    @Test
    void aProtectedEmailNeverMatchesASenderOrRecipientFilter() {
        seedProtectedAndNormal();
        fixture.email("sent to doctor").outbound().from("me@example.com", null).to("ext@example.org")
                .cc("doctor@clinic.example").at("2026-03-10T12:00:00Z").insert();
        fixture.email("sent to ext").outbound().from("me@example.com", null).to("ext@example.org")
                .at("2026-03-10T13:00:00Z").insert();

        assertThat(subjects(from("bank"))).containsExactly("diagnosis follow-up");
        assertThat(subjects(from("alerts@bank.example"))).isEmpty();
        assertThat(subjects(to("ext@example.org"))).containsExactly("sent to ext");
        assertThat(subjects(to("me@example.com"))).containsExactly("diagnosis follow-up");
    }

    @Test
    void aProtectedEmailNeverMatchesDirectionOrFlagFilters() {
        seedProtectedAndNormal();
        Crit inbound = crit();
        inbound.direction = Direction.INBOUND;
        Crit unread = crit();
        unread.unreadOnly = true;
        Crit files = crit();
        files.hasAttachments = true;

        assertThat(subjects(inbound)).containsExactly("diagnosis follow-up");
        assertThat(subjects(unread)).containsExactly("diagnosis follow-up");
        assertThat(subjects(files)).containsExactly("diagnosis follow-up");
    }

    @Test
    void accountAndDateFiltersStillReturnProtectedEmailsForRedaction() {
        seedProtectedAndNormal();
        Crit day = between("2026-03-10", "2026-03-10");
        day.account = "main";

        assertThat(subjects(crit())).containsExactly("diagnosis follow-up", "diagnosis results");
        assertThat(subjects(day)).containsExactly("diagnosis follow-up", "diagnosis results");
    }

    @Test
    void theSqlExclusionAppliesThePolicyAddressRules() {
        fixture.email("subdomain").from("Alerts@Mail.BANK.example.", null).body("probe").insert();
        fixture.email("excluded address").from("doctor@clinic.example", null).body("probe").insert();
        fixture.email("lookalike domain").from("alerts@notbank.example", null).body("probe").insert();
        fixture.email("other clinic address").from("nurse@clinic.example", null).body("probe").insert();
        fixture.email("protected only in cc").from("ext@example.org", null).cc("alerts@bank.example")
                .body("probe").insert();
        fixture.email("no sender").from(null, null).body("probe").insert();

        assertThat(subjects(text("probe"))).containsExactlyInAnyOrder(
                "lookalike domain", "other clinic address", "protected only in cc", "no sender");
    }

    /** The SQL exclusion and {@link PrivacyPolicy#isProtected(Participants)} must agree on every case. */
    @Test
    void theSqlExclusionAgreesWithThePolicyOnEveryCase() {
        record Case(String subject, boolean outbound, String from, List<String> to, List<String> cc) {
        }
        List<Case> cases = List.of(
                new Case("in plain", false, "ext@example.org", List.of("me@example.com"), List.of()),
                new Case("in bank", false, "alerts@bank.example", List.of("me@example.com"), List.of()),
                new Case("in sub bank", false, "x@a.b.bank.example", List.of(), List.of()),
                new Case("in dotted", false, "x@bank.example.", List.of(), List.of()),
                new Case("in upper", false, "DOCTOR@Clinic.Example", List.of(), List.of()),
                new Case("in padded", false, "\tdoctor@clinic.example ", List.of(), List.of()),
                new Case("in lookalike", false, "x@notbank.example", List.of(), List.of()),
                new Case("in bank in to", false, "ext@example.org", List.of("alerts@bank.example"), List.of()),
                new Case("in no at", false, "bank.example", List.of(), List.of()),
                new Case("in double at", false, "a@bank.example@other.example", List.of(), List.of()),
                new Case("out plain", true, "me@example.com", List.of("ext@example.org"), List.of("b@example.org")),
                new Case("out second to", true, "me@example.com", List.of("ext@example.org", "x@bank.example"),
                        List.of()),
                new Case("out second cc", true, "me@example.com", List.of("ext@example.org"),
                        List.of("b@example.org", "doctor@clinic.example")),
                new Case("out protected sender only", true, "alerts@bank.example", List.of("ext@example.org"),
                        List.of()));
        for (Case c : cases) {
            EmailFixture.Email email = fixture.email(c.subject()).from(c.from(), null).body("probe");
            if (c.outbound()) {
                email.outbound();
            }
            if (!c.to().isEmpty()) {
                email.to(c.to().toArray(String[]::new));
            }
            if (!c.cc().isEmpty()) {
                email.cc(c.cc().toArray(String[]::new));
            }
            email.insert();
        }

        List<String> expected = cases.stream()
                .filter(c -> !PRIVACY.isProtected(new Participants(c.from(), c.to(), c.cc(), c.outbound())))
                .map(Case::subject)
                .toList();
        assertThat(expected).hasSizeBetween(1, cases.size() - 1);
        assertThat(subjects(text("probe"))).containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    void withAnEmptyPolicyNothingIsExcluded() {
        seedProtectedAndNormal();
        JdbcEmailQueryRepository open = new JdbcEmailQueryRepository(
                jdbc, List.of("me@example.com"), new PrivacyPolicy(List.of(), List.of()));

        assertThat(open.search(text("diagnosis").build(), MADRID)).hasSize(2);
    }

    // --- 16. constructor -------------------------------------------------------------------------------------

    @Test
    void rejectsAnEmptyOrBlankOwnAddressList() {
        assertThatThrownBy(() -> new JdbcEmailQueryRepository(jdbc, List.of(), PRIVACY))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JdbcEmailQueryRepository(jdbc, List.of(" ", ""), PRIVACY))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ownAddressesAreTrimmedAndLowercased() {
        JdbcEmailQueryRepository padded = new JdbcEmailQueryRepository(jdbc, List.of("  ME@Example.COM "), PRIVACY);
        fixture.email("direct").to("me@example.com").insert();

        assertThat(padded.search(subject("direct").build(), MADRID)).singleElement()
                .satisfies(row -> assertThat(row.directRecipient()).isTrue());
    }
}
