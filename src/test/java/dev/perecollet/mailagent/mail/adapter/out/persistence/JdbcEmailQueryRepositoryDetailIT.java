package dev.perecollet.mailagent.mail.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.perecollet.mailagent.TestcontainersConfiguration;
import dev.perecollet.mailagent.mail.application.port.out.AttachmentRow;
import dev.perecollet.mailagent.mail.application.port.out.EmailRow;
import dev.perecollet.mailagent.mail.domain.AttachmentLocation;
import dev.perecollet.mailagent.mail.domain.Direction;
import dev.perecollet.mailagent.mail.domain.PrivacyPolicy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** {@code findEmail}, {@code findAttachments}, {@code findAttachmentLocation} and {@code findThread}; {@code search} lives in its own IT. */
@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class JdbcEmailQueryRepositoryDetailIT {

    /** Protects one domain and one address (design D6); every fixture address is anonymized. */
    private static final PrivacyPolicy PRIVACY =
            new PrivacyPolicy(List.of("bank.example"), List.of("doctor@clinic.example"));

    private static final int MAX = 21;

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

    private List<Long> thread(long id) {
        return repository.findThread(id, MAX).stream().map(EmailRow::id).toList();
    }

    // --- findEmail -------------------------------------------------------------------------------------------

    @Test
    void findEmailMapsEveryColumnAndKeepsTheFullBody() {
        long id = fixture.email("detail").account("work").from("alice@example.org", "Alice Example")
                .to("me@example.com", "bob@example.org").cc("carol@example.org")
                .at("2026-03-10T09:15:07Z").seen().withAttachments().bodyTruncated()
                .body("x".repeat(900)).insert();

        EmailRow row = repository.findEmail(id).orElseThrow();

        assertThat(row.id()).isEqualTo(id);
        assertThat(row.account()).isEqualTo("work");
        assertThat(row.direction()).isEqualTo(Direction.INBOUND);
        assertThat(row.fromAddress()).isEqualTo("alice@example.org");
        assertThat(row.fromName()).isEqualTo("Alice Example");
        assertThat(row.to()).containsExactly("me@example.com", "bob@example.org");
        assertThat(row.cc()).containsExactly("carol@example.org");
        assertThat(row.subject()).isEqualTo("detail");
        assertThat(row.receivedAt()).isEqualTo(Instant.parse("2026-03-10T09:15:07Z"));
        assertThat(row.seen()).isTrue();
        assertThat(row.hasAttachments()).isTrue();
        assertThat(row.bodyTruncated()).isTrue();
        assertThat(row.bodyStripped()).hasSize(900);
    }

    @Test
    void findEmailMapsAMissingSenderAsNull() {
        long id = fixture.email("anonymous").from(null, null).body(null).insert();

        EmailRow row = repository.findEmail(id).orElseThrow();

        assertThat(row.fromAddress()).isNull();
        assertThat(row.fromName()).isNull();
        assertThat(row.bodyStripped()).isNull();
    }

    @Test
    void findEmailOfAnUnknownOrDeletedEmailIsEmpty() {
        long deleted = fixture.email("gone").deleted().insert();

        assertThat(repository.findEmail(deleted)).isEmpty();
        assertThat(repository.findEmail(987_654)).isEmpty();
    }

    @Test
    void findEmailComputesTheImportanceSignals() {
        fixture.email("sent to alice").outbound().from("me@example.com", null).to("alice@example.org").insert();
        long known = fixture.email("from alice").from("alice@example.org", null).to("me@example.com")
                .providerImportant().listUnsubscribe().insert();
        long stranger = fixture.email("from stranger").from("zed@example.org", null).to("someone@example.org")
                .cc("me@example.com").insert();

        EmailRow knownRow = repository.findEmail(known).orElseThrow();
        assertThat(knownRow.directRecipient()).isTrue();
        assertThat(knownRow.knownCorrespondent()).isTrue();
        assertThat(knownRow.providerImportant()).isTrue();
        assertThat(knownRow.hasListUnsubscribe()).isTrue();

        EmailRow strangerRow = repository.findEmail(stranger).orElseThrow();
        assertThat(strangerRow.directRecipient()).isFalse();
        assertThat(strangerRow.knownCorrespondent()).isFalse();
    }

    // --- findAttachments -------------------------------------------------------------------------------------

    @Test
    void findAttachmentsListsNonInlinePartsInIdOrder() {
        long email = fixture.email("with files").withAttachments().insert();
        long other = fixture.email("other").withAttachments().insert();
        long first = fixture.attachment(email).name("invoice.pdf").type("application/pdf").size(2048L).insert();
        long second = fixture.attachment(email).name("photo.png").type("image/png").size(10L).insert();
        fixture.attachment(other).name("elsewhere.pdf").insert();

        assertThat(repository.findAttachments(email)).containsExactly(
                new AttachmentRow(first, email, "invoice.pdf", "application/pdf", 2048),
                new AttachmentRow(second, email, "photo.png", "image/png", 10));
    }

    @Test
    void findAttachmentsExcludesInlinePartsAndDefaultsMissingNameAndSize() {
        long email = fixture.email("with files").withAttachments().insert();
        fixture.attachment(email).name("logo.png").type("image/png").inline().insert();
        long unnamed = fixture.attachment(email).name(null).size(null).type("application/octet-stream").insert();

        assertThat(repository.findAttachments(email)).containsExactly(
                new AttachmentRow(unnamed, email, "(unnamed)", "application/octet-stream", 0));
    }

    @Test
    void findAttachmentsListsEveryExtractionStatus() {
        long email = fixture.email("with files").withAttachments().insert();
        fixture.attachment(email).name("a.pdf").status("DONE").insert();
        fixture.attachment(email).name("b.pdf").status("SKIPPED").insert();
        fixture.attachment(email).name("c.pdf").status("FAILED").insert();

        assertThat(repository.findAttachments(email)).extracting(AttachmentRow::filename)
                .containsExactly("a.pdf", "b.pdf", "c.pdf");
    }

    @Test
    void findAttachmentsOfAnEmailWithoutThemUnknownOrDeletedIsEmpty() {
        long plain = fixture.email("plain").insert();
        long deleted = fixture.email("gone").deleted().insert();
        fixture.attachment(deleted).name("hidden.pdf").insert();

        assertThat(repository.findAttachments(plain)).isEmpty();
        assertThat(repository.findAttachments(deleted)).isEmpty();
        assertThat(repository.findAttachments(987_654)).isEmpty();
    }

    // --- findAttachmentLocation ------------------------------------------------------------------------------

    @Test
    void findAttachmentLocationReturnsWhereThePartLivesOnTheServer() {
        long email = fixture.email("invoice").account("work").folder("Archive/2026").insert();
        long attachment = fixture.attachment(email).name("invoice.pdf").part("2.1").size(4096L).insert();
        long uid = jdbc.sql("SELECT uid FROM email WHERE id = :id").param("id", email).query(Long.class).single();

        assertThat(repository.findAttachmentLocation(attachment)).contains(new AttachmentLocation(
                attachment, "work", "Archive/2026", 1, uid, "2.1", "invoice.pdf", "application/pdf", 4096L));
    }

    @Test
    void findAttachmentLocationKeepsAMissingNameAndSizeAsNull() {
        long email = fixture.email("unnamed").insert();
        long attachment = fixture.attachment(email).name(null).size(null).insert();

        AttachmentLocation location = repository.findAttachmentLocation(attachment).orElseThrow();

        assertThat(location.filename()).isNull();
        assertThat(location.sizeBytes()).isNull();
    }

    @Test
    void findAttachmentLocationOfAnInlinePartDeletedEmailOrUnknownIdIsEmpty() {
        long live = fixture.email("live").insert();
        long inline = fixture.attachment(live).name("logo.png").type("image/png").inline().insert();
        long deleted = fixture.email("gone").deleted().insert();
        long ofDeleted = fixture.attachment(deleted).name("hidden.pdf").insert();

        assertThat(repository.findAttachmentLocation(inline)).isEmpty();
        assertThat(repository.findAttachmentLocation(ofDeleted)).isEmpty();
        assertThat(repository.findAttachmentLocation(987_654)).isEmpty();
    }

    // --- findThread: headers ---------------------------------------------------------------------------------

    private long reply(String subject, String id, String parent, int minute, String... references) {
        return fixture.email(subject).messageId(id).inReplyTo(parent).references(references)
                .at("2026-03-10T10:%02d:00Z".formatted(minute)).insert();
    }

    @Test
    void aLinearThreadIsTheSameFromEverySeedOldestFirst() {
        long a = fixture.email("a").messageId("a@example.com").at("2026-03-10T10:00:00Z").insert();
        long b = reply("b", "b@example.com", "a@example.com", 1, "a@example.com");
        long c = reply("c", "c@example.com", "b@example.com", 2, "a@example.com", "b@example.com");

        assertThat(thread(a)).containsExactly(a, b, c);
        assertThat(thread(b)).containsExactly(a, b, c);
        assertThat(thread(c)).containsExactly(a, b, c);
    }

    @Test
    void aThreadSpansAccountsAndIncludesOwnSentReplies() {
        long a = fixture.email("a").account("first").messageId("a@example.com").at("2026-03-10T10:00:00Z").insert();
        long b = fixture.email("b").account("second").messageId("b@example.com").inReplyTo("a@example.com")
                .at("2026-03-10T10:01:00Z").insert();
        long own = fixture.email("c").account("first").folder("Sent").outbound().messageId("c@example.com")
                .inReplyTo("b@example.com").references("a@example.com", "b@example.com")
                .at("2026-03-10T10:02:00Z").insert();

        assertThat(thread(a)).containsExactly(a, b, own);
    }

    @Test
    void aBranchingThreadIsCompleteFromAnyLeaf() {
        long a = fixture.email("a").messageId("a@example.com").at("2026-03-10T10:00:00Z").insert();
        long b1 = reply("b1", "b1@example.com", "a@example.com", 1, "a@example.com");
        long b2 = reply("b2", "b2@example.com", "a@example.com", 2, "a@example.com");
        long c = reply("c", "c@example.com", "b1@example.com", 3, "a@example.com", "b1@example.com");

        assertThat(thread(c)).containsExactly(a, b1, b2, c);
        assertThat(thread(b2)).containsExactly(a, b1, b2, c);
    }

    @Test
    void aMissingMiddleMessageIsBridgedThroughReferences() {
        long a = fixture.email("a").messageId("a@example.com").at("2026-03-10T10:00:00Z").insert();
        // b@example.com was never indexed
        long c = reply("c", "c@example.com", "b@example.com", 2, "a@example.com", "b@example.com");
        long d = fixture.email("d").messageId("d@example.com").inReplyTo("b@example.com")
                .references("a@example.com", "b@example.com").at("2026-03-10T10:03:00Z").insert();

        assertThat(thread(a)).containsExactly(a, c, d);
        assertThat(thread(d)).containsExactly(a, c, d);
    }

    @Test
    void headerCyclesAndSelfRepliesTerminateWithEachMessageOnce() {
        long x = fixture.email("x").messageId("x@example.com").inReplyTo("y@example.com")
                .at("2026-03-10T10:00:00Z").insert();
        long y = fixture.email("y").messageId("y@example.com").inReplyTo("x@example.com")
                .at("2026-03-10T10:01:00Z").insert();
        long z = fixture.email("z").messageId("z@example.com").inReplyTo("z@example.com")
                .references("z@example.com").at("2026-03-10T10:02:00Z").insert();

        assertThat(thread(x)).containsExactly(x, y);
        assertThat(thread(z)).containsExactly(z);
    }

    // --- findThread: truncation ------------------------------------------------------------------------------

    /** A linear chain of {@code count} messages, oldest first; every one references all its ancestors. */
    private List<Long> chain(int count) {
        List<Long> ids = new ArrayList<>();
        List<String> ancestors = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            String id = "m%02d@example.com".formatted(i);
            long row = fixture.email("m" + i).messageId(id)
                    .inReplyTo(i == 1 ? null : "m%02d@example.com".formatted(i - 1))
                    .references(ancestors.toArray(String[]::new))
                    .at("2026-03-10T10:%02d:00Z".formatted(i)).insert();
            ids.add(row);
            ancestors.add(id);
        }
        return ids;
    }

    @Test
    void aThreadWithinTheLimitIsReturnedWhole() {
        List<Long> ids = chain(20);

        assertThat(thread(ids.get(5))).containsExactlyElementsOf(ids);
    }

    @Test
    void aThreadJustOverTheLimitKeepsTheAnchorAndTheNewestOthers() {
        List<Long> ids = chain(21);

        assertThat(thread(ids.get(0))).containsExactlyElementsOf(ids);
        // anchor is the oldest: it is kept, so the second oldest is the one that falls out
        assertThat(repository.findThread(ids.get(0), 20)).extracting(EmailRow::id)
                .containsExactlyElementsOf(Stream.concat(
                        Stream.of(ids.get(0)), ids.subList(2, 21).stream()).toList());
    }

    @Test
    void aLongThreadKeepsTheAnchorPlusTheNewestMessagesOldestFirst() {
        List<Long> ids = chain(25);

        List<Long> fromOldest = new ArrayList<>();
        fromOldest.add(ids.get(0));
        fromOldest.addAll(ids.subList(5, 25));
        assertThat(thread(ids.get(0))).containsExactlyElementsOf(fromOldest);
        assertThat(repository.findThread(ids.get(0), 3)).extracting(EmailRow::id)
                .containsExactly(ids.get(0), ids.get(23), ids.get(24));
    }

    @Test
    void aMiddleAnchorIsKeptInsideTheNewestWindowInChronologicalOrder() {
        List<Long> ids = chain(25);

        assertThat(repository.findThread(ids.get(10), 3)).extracting(EmailRow::id)
                .containsExactly(ids.get(10), ids.get(23), ids.get(24));
        assertThat(repository.findThread(ids.get(24), 3)).extracting(EmailRow::id)
                .containsExactly(ids.get(22), ids.get(23), ids.get(24));
    }

    @Test
    void findThreadRejectsAMaxBelowOne() {
        long id = fixture.email("a").insert();

        assertThatThrownBy(() -> repository.findThread(id, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repository.findThread(id, -1)).isInstanceOf(IllegalArgumentException.class);
    }

    // --- findThread: subject fallback ------------------------------------------------------------------------

    private EmailFixture.Email conversation(String subject, String from, String to) {
        return fixture.email(subject).subjectNormalized("Quarterly plan").from(from, null).to(to);
    }

    @Test
    void emailsWithoutHeadersJoinBySubjectAndAnExternalParticipant() {
        long first = conversation("Quarterly plan", "ext@example.org", "me@example.com")
                .at("2026-03-10T10:00:00Z").insert();
        long second = conversation("Re: Quarterly plan", "me@example.com", "ext@example.org")
                .at("2026-03-12T10:00:00Z").insert();

        assertThat(thread(first)).containsExactly(first, second);
        assertThat(thread(second)).containsExactly(first, second);
    }

    @Test
    void theFallbackAlsoRunsWhenTheOnlyHeaderLinkIsAnUnindexedParent() {
        long first = conversation("Re: Quarterly plan", "ext@example.org", "me@example.com")
                .inReplyTo("ghost@example.com").references("ghost@example.com").at("2026-03-10T10:00:00Z").insert();
        long second = conversation("Quarterly plan", "me@example.com", "ext@example.org")
                .at("2026-03-11T10:00:00Z").insert();

        assertThat(thread(first)).containsExactly(first, second);
    }

    @Test
    void theFallbackMatchesTheSubjectIgnoringCase() {
        long first = fixture.email("s1").subjectNormalized("Quarterly Plan").from("ext@example.org", null)
                .at("2026-03-10T10:00:00Z").insert();
        long second = fixture.email("s2").subjectNormalized("quarterly plan").from("ext@example.org", null)
                .at("2026-03-11T10:00:00Z").insert();

        assertThat(thread(first)).containsExactly(first, second);
    }

    @Test
    void theFallbackDoesNotJoinOnOwnAddressesAlone() {
        long first = conversation("s1", "ext1@example.org", "me@example.com").at("2026-03-10T10:00:00Z").insert();
        conversation("s2", "ext2@example.org", "me.alias@example.com").at("2026-03-11T10:00:00Z").insert();

        assertThat(thread(first)).containsExactly(first);
    }

    @Test
    void theFallbackWindowIsSevenHundredAndTwentyHoursInclusive() {
        long first = conversation("s1", "ext@example.org", "me@example.com").at("2026-03-01T10:00:00Z").insert();
        long edge = conversation("s2", "ext@example.org", "me@example.com").at("2026-03-31T10:00:00Z").insert();
        conversation("s3", "ext@example.org", "me@example.com").at("2026-03-31T10:00:01Z").insert();
        conversation("s4", "ext@example.org", "me@example.com").at("2026-01-30T09:59:59Z").insert();

        assertThat(thread(first)).containsExactly(first, edge);
    }

    @Test
    void theFallbackLeavesOutProtectedCandidatesButKeepsAProtectedAnchor() {
        long probe = fixture.email("probe").subjectNormalized("Quarterly plan").from("ext@example.org", null)
                .to("me@example.com").cc("alerts@bank.example").at("2026-03-10T10:00:00Z").insert();
        long hidden = fixture.email("hidden").subjectNormalized("Quarterly plan").from("alerts@bank.example", null)
                .to("me@example.com").at("2026-03-11T10:00:00Z").insert();
        long normal = conversation("normal", "ext@example.org", "me@example.com")
                .at("2026-03-12T10:00:00Z").insert();

        assertThat(thread(probe)).containsExactly(probe, normal);
        assertThat(thread(hidden)).contains(hidden);
    }

    @Test
    void theFallbackSkipsMailingListCandidatesButKeepsTheAnchor() {
        long first = conversation("s1", "ext@example.org", "me@example.com").at("2026-03-10T10:00:00Z").insert();
        conversation("s2", "ext@example.org", "me@example.com").listUnsubscribe().at("2026-03-11T10:00:00Z").insert();
        long normal = conversation("s3", "ext@example.org", "me@example.com").at("2026-03-12T10:00:00Z").insert();
        long newsletter = conversation("s4", "ext@example.org", "me@example.com").listUnsubscribe()
                .at("2026-03-20T10:00:00Z").insert();

        assertThat(thread(first)).containsExactly(first, normal);
        assertThat(thread(newsletter)).contains(newsletter);
    }

    @Test
    void theFallbackDoesNotJoinDifferentSubjects() {
        long first = conversation("s1", "ext@example.org", "me@example.com").at("2026-03-10T10:00:00Z").insert();
        fixture.email("s2").subjectNormalized("Something else").from("ext@example.org", null)
                .at("2026-03-11T10:00:00Z").insert();

        assertThat(thread(first)).containsExactly(first);
    }

    @Test
    void theFallbackNeverRunsForAnEmptyOrMissingNormalizedSubject() {
        long blank = fixture.email("s1").subjectNormalized("  ").from("ext@example.org", null)
                .at("2026-03-10T10:00:00Z").insert();
        fixture.email("s2").subjectNormalized("  ").from("ext@example.org", null).at("2026-03-11T10:00:00Z").insert();
        long missing = fixture.email("s3").from("ext@example.org", null).at("2026-03-10T10:00:00Z").insert();
        fixture.email("s4").from("ext@example.org", null).at("2026-03-11T10:00:00Z").insert();

        assertThat(thread(blank)).containsExactly(blank);
        assertThat(thread(missing)).containsExactly(missing);
    }

    @Test
    void theFallbackIsSkippedWhenHeadersAlreadyFoundAThread() {
        long a = conversation("a", "ext@example.org", "me@example.com").messageId("a@example.com")
                .at("2026-03-10T10:00:00Z").insert();
        long b = conversation("b", "me@example.com", "ext@example.org").messageId("b@example.com")
                .inReplyTo("a@example.com").at("2026-03-10T11:00:00Z").insert();
        conversation("c", "ext@example.org", "me@example.com").at("2026-03-10T12:00:00Z").insert();

        assertThat(thread(a)).containsExactly(a, b);
    }

    @Test
    void emailsWithoutMessageIdAreNotCollapsedByTheFallback() {
        long first = conversation("s1", "ext@example.org", "me@example.com").noMessageId()
                .at("2026-03-10T10:00:00Z").insert();
        long second = conversation("s2", "ext@example.org", "me@example.com").noMessageId()
                .at("2026-03-10T11:00:00Z").insert();

        assertThat(thread(first)).containsExactly(first, second);
    }

    // --- findThread: deleted, dedup, unknown -----------------------------------------------------------------

    @Test
    void aDeletedMiddleMessageIsExcludedButTheChainStaysLinked() {
        long a = fixture.email("a").messageId("a@example.com").at("2026-03-10T10:00:00Z").insert();
        fixture.email("b").messageId("b@example.com").inReplyTo("a@example.com").references("a@example.com")
                .at("2026-03-10T10:01:00Z").deleted().insert();
        long c = reply("c", "c@example.com", "b@example.com", 2, "a@example.com", "b@example.com");

        assertThat(thread(a)).containsExactly(a, c);
        assertThat(thread(c)).containsExactly(a, c);
    }

    @Test
    void aDeletedOrUnknownSeedGivesAnEmptyThread() {
        long deleted = fixture.email("gone").messageId("a@example.com").deleted().insert();
        fixture.email("reply").messageId("b@example.com").inReplyTo("a@example.com").insert();

        assertThat(thread(deleted)).isEmpty();
        assertThat(thread(987_654)).isEmpty();
    }

    @Test
    void theSameMessageInTwoFoldersAppearsOnceAndTheSeedsCopyWins() {
        long inbox = fixture.email("shared").messageId("a@example.com").folder("INBOX")
                .at("2026-03-10T10:00:00Z").insert();
        long sent = fixture.email("shared").messageId("a@example.com").folder("Sent")
                .at("2026-03-10T10:00:00Z").insert();
        long reply = reply("reply", "b@example.com", "a@example.com", 5, "a@example.com");

        assertThat(thread(inbox)).containsExactly(inbox, reply);
        assertThat(thread(sent)).containsExactly(sent, reply);
        assertThat(thread(reply)).hasSize(2).contains(reply);
    }
}
