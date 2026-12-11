package dev.perecollet.mailagent.mail.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.perecollet.mailagent.mail.application.port.out.AttachmentRow;
import dev.perecollet.mailagent.mail.application.port.out.EmailQueryRepository;
import dev.perecollet.mailagent.mail.application.port.out.EmailRow;
import dev.perecollet.mailagent.mail.domain.AttachmentLocation;
import dev.perecollet.mailagent.mail.domain.DayDigest;
import dev.perecollet.mailagent.mail.domain.DayDigestCriteria;
import dev.perecollet.mailagent.mail.domain.Direction;
import dev.perecollet.mailagent.mail.domain.EmailDetail;
import dev.perecollet.mailagent.mail.domain.EmailSummary;
import dev.perecollet.mailagent.mail.domain.EmailView;
import dev.perecollet.mailagent.mail.domain.ImportancePolicy;
import dev.perecollet.mailagent.mail.domain.PrivacyPolicy;
import dev.perecollet.mailagent.mail.domain.ProtectedEmail;
import dev.perecollet.mailagent.mail.domain.SearchCriteria;
import dev.perecollet.mailagent.mail.domain.ThreadView;
import dev.perecollet.mailagent.mail.domain.UnansweredCriteria;
import dev.perecollet.mailagent.mail.domain.UnansweredItem;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

class MailQueryServiceTest {

    private static final ZoneId ZONE = ZoneId.of("Europe/Madrid");
    private static final Instant NOW = Instant.parse("2026-03-15T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZONE);

    private final EmailQueryRepository repository = mock(EmailQueryRepository.class);
    private final MailQueryService service = new MailQueryService(
            repository,
            new PrivacyPolicy(List.of("bank.example"), List.of("lawyer@firm.example")),
            new ImportancePolicy(),
            CLOCK);

    // --- fixtures --------------------------------------------------------------------------------------------

    private static EmailRow inbound(long id, String from, List<String> to, List<String> cc) {
        return new EmailRow(id, "main", Direction.INBOUND, from, null, to, cc, "Subject " + id,
                NOW.minusSeconds(3600L * id), false, false, "Body " + id, false,
                false, false, false, false);
    }

    private static EmailRow outbound(long id, List<String> to, List<String> cc) {
        return new EmailRow(id, "main", Direction.OUTBOUND, "me@mine.example", null, to, cc, "Subject " + id,
                NOW.minusSeconds(3600L * id), true, false, "Body " + id, false,
                false, false, false, false);
    }

    private static EmailRow plain(long id) {
        return inbound(id, "friend" + id + "@friend.example", List.of("me@mine.example"), List.of());
    }

    private static EmailRow protectedRow(long id) {
        return inbound(id, "alerts@bank.example", List.of("me@mine.example"), List.of());
    }

    private static EmailRow withBody(EmailRow r, String body, boolean truncated) {
        return new EmailRow(r.id(), r.account(), r.direction(), r.fromAddress(), r.fromName(), r.to(), r.cc(),
                r.subject(), r.receivedAt(), r.seen(), r.hasAttachments(), body, truncated,
                r.providerImportant(), r.hasListUnsubscribe(), r.directRecipient(), r.knownCorrespondent());
    }

    private static EmailRow withSignals(EmailRow r, boolean providerImportant, boolean unsubscribe) {
        return new EmailRow(r.id(), r.account(), r.direction(), r.fromAddress(), r.fromName(), r.to(), r.cc(),
                r.subject(), r.receivedAt(), r.seen(), r.hasAttachments(), r.bodyStripped(), r.bodyTruncated(),
                providerImportant, unsubscribe, r.directRecipient(), r.knownCorrespondent());
    }

    private static SearchCriteria anySearch() {
        return new SearchCriteria(null, null, null, null, null, null, null, null, false, false, null);
    }

    // --- search ----------------------------------------------------------------------------------------------

    @Test
    void searchReturnsOnlyAProtectedEmailForAProtectedSender() {
        when(repository.search(any(), any())).thenReturn(List.of(protectedRow(1)));

        List<EmailView> result = service.search(anySearch());

        assertThat(result).singleElement().isInstanceOf(ProtectedEmail.class);
        ProtectedEmail email = (ProtectedEmail) result.get(0);
        assertThat(email.id()).isEqualTo(1);
        assertThat(email.account()).isEqualTo("main");
        assertThat(email.date().toInstant()).isEqualTo(NOW.minusSeconds(3600));
    }

    @Test
    void searchMixesSummariesAndProtectedEmails() {
        when(repository.search(any(), any())).thenReturn(List.of(plain(1), protectedRow(2), plain(3)));

        assertThat(service.search(anySearch())).hasSize(3).satisfiesExactly(
                v -> assertThat(v).isInstanceOf(EmailSummary.class),
                v -> assertThat(v).isInstanceOf(ProtectedEmail.class),
                v -> assertThat(v).isInstanceOf(EmailSummary.class));
    }

    @Test
    void searchUsesTheClockZone() {
        when(repository.search(any(), any())).thenReturn(List.of(plain(1)));

        List<EmailView> result = service.search(anySearch());

        verify(repository).search(any(), eq(ZONE));
        assertThat(result.get(0).date().getOffset()).isEqualTo(ZONE.getRules().getOffset(NOW));
    }

    @Test
    void anOutboundEmailWithAProtectedCcIsProtected() {
        when(repository.search(any(), any())).thenReturn(List.of(
                outbound(1, List.of("friend@friend.example"), List.of("lawyer@firm.example"))));

        assertThat(service.search(anySearch())).singleElement().isInstanceOf(ProtectedEmail.class);
    }

    @Test
    void anInboundEmailWithAProtectedCcIsNotProtected() {
        when(repository.search(any(), any())).thenReturn(List.of(
                inbound(1, "friend@friend.example", List.of("me@mine.example"), List.of("lawyer@firm.example"))));

        assertThat(service.search(anySearch())).singleElement().isInstanceOf(EmailSummary.class);
    }

    @Test
    void summariesListAtMostThreeRecipients() {
        when(repository.search(any(), any())).thenReturn(List.of(inbound(1, "friend@friend.example",
                List.of("a@one.example", "b@one.example", "c@one.example", "d@one.example"), List.of())));

        EmailSummary summary = (EmailSummary) service.search(anySearch()).get(0);

        assertThat(summary.recipients()).hasSize(3);
    }

    @Test
    void searchCapsTheResultToTheCriteriaLimit() {
        when(repository.search(any(), any())).thenReturn(List.of(plain(1), plain(2), plain(3), plain(4)));

        List<EmailView> result = service.search(
                new SearchCriteria(null, null, null, null, null, null, null, null, false, false, 2));

        assertThat(result).extracting(EmailView::id).containsExactly(1L, 2L);
    }

    @Test
    void findUnansweredCapsTheResultToTheCriteriaLimit() {
        when(repository.findUnanswered(any(), any(), any())).thenReturn(List.of(
                outbound(1, List.of("a@friend.example"), List.of()), outbound(2, List.of("b@friend.example"), List.of()),
                outbound(3, List.of("c@friend.example"), List.of())));

        List<UnansweredItem> items = service.find(new UnansweredCriteria(null, null, null, null, null, 2));

        assertThat(items).extracting(i -> i.email().id()).containsExactly(1L, 2L);
    }

    // --- view and locate (owner only) -------------------------------------------------------------------------

    @Test
    void viewShowsAProtectedEmailInFullToTheOwner() {
        when(repository.findEmail(1)).thenReturn(Optional.of(protectedRow(1)));
        when(repository.findAttachments(1)).thenReturn(List.of(
                new AttachmentRow(7, 1, "statement.pdf", "application/pdf", 2048)));

        EmailDetail detail = service.view(1).orElseThrow();

        assertThat(detail.sender()).isEqualTo("alerts@bank.example");
        assertThat(detail.subject()).isEqualTo("Subject 1");
        assertThat(detail.bodyStripped()).isEqualTo("Body 1");
        assertThat(detail.attachments()).extracting(a -> a.filename()).containsExactly("statement.pdf");
    }

    @Test
    void viewCutsALongBodyAndIsEmptyForAnUnknownEmail() {
        when(repository.findEmail(1)).thenReturn(Optional.of(withBody(plain(1), "x".repeat(5000), false)));
        when(repository.findEmail(99)).thenReturn(Optional.empty());

        assertThat(service.view(1).orElseThrow().bodyStripped()).hasSize(4000);
        assertThat(service.view(99)).isEmpty();
    }

    @Test
    void locateReturnsTheRepositoryLocation() {
        AttachmentLocation location = new AttachmentLocation(
                7, "main", "INBOX", 1, 42, "2", "invoice.pdf", "application/pdf", 2048L);
        when(repository.findAttachmentLocation(7)).thenReturn(Optional.of(location));
        when(repository.findAttachmentLocation(8)).thenReturn(Optional.empty());

        assertThat(service.locate(7)).contains(location);
        assertThat(service.locate(8)).isEmpty();
    }

    // --- get -------------------------------------------------------------------------------------------------

    @Test
    void getOfAProtectedEmailNeverLoadsAttachments() {
        when(repository.findEmail(1)).thenReturn(Optional.of(protectedRow(1)));

        Optional<EmailView> result = service.get(1);

        assertThat(result).containsInstanceOf(ProtectedEmail.class);
        verify(repository, never()).findAttachments(anyLong());
    }

    @Test
    void getOfAnUnknownEmailIsEmpty() {
        when(repository.findEmail(99)).thenReturn(Optional.empty());

        assertThat(service.get(99)).isEmpty();
    }

    @Test
    void getCutsALongBodyToFourThousandCharactersAndFlagsIt() {
        when(repository.findEmail(1)).thenReturn(Optional.of(withBody(plain(1), "x".repeat(5000), false)));
        when(repository.findAttachments(1)).thenReturn(List.of());

        EmailDetail detail = (EmailDetail) service.get(1).orElseThrow();

        assertThat(detail.bodyStripped()).hasSize(4000);
        assertThat(detail.bodyTruncated()).isTrue();
    }

    @Test
    void getKeepsAShortBodyAndPropagatesTheStoredTruncationFlag() {
        when(repository.findEmail(1)).thenReturn(Optional.of(withBody(plain(1), "short", true)));
        when(repository.findAttachments(1)).thenReturn(List.of());

        EmailDetail detail = (EmailDetail) service.get(1).orElseThrow();

        assertThat(detail.bodyStripped()).isEqualTo("short");
        assertThat(detail.bodyTruncated()).isTrue();
    }

    @Test
    void getDoesNotFlagAShortCompleteBody() {
        when(repository.findEmail(1)).thenReturn(Optional.of(withBody(plain(1), "short", false)));
        when(repository.findAttachments(1)).thenReturn(List.of());

        assertThat(((EmailDetail) service.get(1).orElseThrow()).bodyTruncated()).isFalse();
    }

    @Test
    void getMapsAttachments() {
        when(repository.findEmail(1)).thenReturn(Optional.of(plain(1)));
        when(repository.findAttachments(1)).thenReturn(List.of(
                new AttachmentRow(7, 1, "invoice.pdf", "application/pdf", 2048)));

        EmailDetail detail = (EmailDetail) service.get(1).orElseThrow();

        assertThat(detail.attachments()).singleElement().satisfies(a -> {
            assertThat(a.id()).isEqualTo(7);
            assertThat(a.filename()).isEqualTo("invoice.pdf");
            assertThat(a.contentType()).isEqualTo("application/pdf");
            assertThat(a.sizeBytes()).isEqualTo(2048);
        });
    }

    // --- thread ----------------------------------------------------------------------------------------------

    @Test
    void threadRedactsEachMessageIndividually() {
        when(repository.findThread(eq(2L), anyInt())).thenReturn(List.of(plain(1), plain(2), protectedRow(3)));

        ThreadView thread = service.getThread(2).orElseThrow();

        assertThat(thread.truncated()).isFalse();
        assertThat(thread.messages()).satisfiesExactly(
                v -> assertThat(v).isInstanceOf(EmailSummary.class),
                v -> assertThat(v).isInstanceOf(EmailSummary.class),
                v -> assertThat(v).isInstanceOf(ProtectedEmail.class));
    }

    @Test
    void aProtectedAnchorYieldsOnlyItselfEvenWithOtherMessagesInTheThread() {
        when(repository.findThread(eq(2L), anyInt())).thenReturn(List.of(plain(1), protectedRow(2), plain(3)));

        ThreadView thread = service.getThread(2).orElseThrow();

        assertThat(thread.truncated()).isFalse();
        assertThat(thread.messages()).singleElement().isInstanceOf(ProtectedEmail.class);
        assertThat(thread.messages().get(0).id()).isEqualTo(2);
    }

    @Test
    void aThreadWithoutTheAnchorIsEmpty() {
        when(repository.findThread(eq(5L), anyInt())).thenReturn(List.of(plain(1), plain(2)));

        assertThat(service.getThread(5)).isEmpty();
    }

    private static List<EmailRow> rows(int count) {
        List<EmailRow> rows = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            rows.add(plain(i));
        }
        return rows;
    }

    @Test
    void threadOfTwentyOneMessagesDropsTheOldestNonAnchorRowAndKeepsTheRestOldestFirst() {
        when(repository.findThread(10, 21)).thenReturn(rows(21));

        ThreadView thread = service.getThread(10).orElseThrow();

        assertThat(thread.truncated()).isTrue();
        assertThat(thread.messages()).extracting(EmailView::id)
                .containsExactlyElementsOf(LongStream.rangeClosed(2, 21).boxed().toList());
    }

    @Test
    void anAnchorThatIsTheOldestRowIsKeptWhenTheThreadIsTruncated() {
        when(repository.findThread(1, 21)).thenReturn(rows(21));

        ThreadView thread = service.getThread(1).orElseThrow();

        assertThat(thread.truncated()).isTrue();
        assertThat(thread.messages()).hasSize(20);
        assertThat(thread.messages()).extracting(EmailView::id)
                .containsExactlyElementsOf(Stream.concat(Stream.of(1L), LongStream.rangeClosed(3, 21).boxed())
                        .toList());
    }

    @Test
    void threadOfTwentyMessagesIsNotTruncated() {
        when(repository.findThread(1, 21)).thenReturn(rows(20));

        ThreadView thread = service.getThread(1).orElseThrow();

        assertThat(thread.truncated()).isFalse();
        assertThat(thread.messages()).hasSize(20);
        assertThat(thread.messages().get(0).id()).isEqualTo(1);
    }

    @Test
    void threadSnippetsAreCutToFiveHundredCharacters() {
        when(repository.findThread(eq(1L), anyInt())).thenReturn(List.of(withBody(plain(1), "y".repeat(2000), false)));

        ThreadView thread = service.getThread(1).orElseThrow();

        assertThat(((EmailSummary) thread.messages().get(0)).snippet()).hasSizeLessThanOrEqualTo(500);
    }

    @Test
    void threadOfAnUnknownEmailIsEmpty() {
        when(repository.findThread(eq(99L), anyInt())).thenReturn(List.of());

        assertThat(service.getThread(99)).isEmpty();
    }

    // --- unanswered ------------------------------------------------------------------------------------------

    @Test
    void unansweredRedactsProtectedRecipientsAndComputesWholeDaysWaiting() {
        EmailRow old = outbound(1, List.of("friend@friend.example"), List.of());
        EmailRow waiting = new EmailRow(old.id(), old.account(), old.direction(), old.fromAddress(), null,
                old.to(), old.cc(), old.subject(), NOW.minusSeconds(3 * 86_400L + 5 * 3600L), true, false,
                old.bodyStripped(), false, false, false, false, false);
        EmailRow toProtected = outbound(2, List.of("support@bank.example"), List.of());
        when(repository.findUnanswered(any(), any(), any())).thenReturn(List.of(waiting, toProtected));

        List<UnansweredItem> items = service.find(
                new UnansweredCriteria(null, null, null, null, null, null));

        assertThat(items).hasSize(2);
        assertThat(items.get(0).email()).isInstanceOf(EmailSummary.class);
        assertThat(items.get(0).daysWaiting()).isEqualTo(3);
        assertThat(items.get(1).email()).isInstanceOf(ProtectedEmail.class);
    }

    @Test
    void unansweredDaysWaitingNeverGoesNegative() {
        EmailRow future = new EmailRow(1, "main", Direction.OUTBOUND, "me@mine.example", null,
                List.of("friend@friend.example"), List.of(), "s", NOW.plusSeconds(600), true, false, "b", false,
                false, false, false, false);
        when(repository.findUnanswered(any(), any(), any())).thenReturn(List.of(future));

        assertThat(service.find(new UnansweredCriteria(null, null, null, null, null, null)))
                .singleElement().extracting(UnansweredItem::daysWaiting).isEqualTo(0L);
    }

    @Test
    void unansweredDefaultsSinceToFourteenDaysAgoAndPassesClockZoneAndInstant() {
        when(repository.findUnanswered(any(), any(), any())).thenReturn(List.of());

        service.find(new UnansweredCriteria(null, null, null, null, null, null));

        ArgumentCaptor<UnansweredCriteria> captor = ArgumentCaptor.forClass(UnansweredCriteria.class);
        verify(repository).findUnanswered(captor.capture(), eq(ZONE), eq(NOW));
        assertThat(captor.getValue().since()).isEqualTo(LocalDate.of(2026, 3, 1));
    }

    @Test
    void unansweredKeepsAnExplicitSince() {
        when(repository.findUnanswered(any(), any(), any())).thenReturn(List.of());
        LocalDate since = LocalDate.of(2026, 2, 1);

        service.find(new UnansweredCriteria(since, null, null, null, null, null));

        ArgumentCaptor<UnansweredCriteria> captor = ArgumentCaptor.forClass(UnansweredCriteria.class);
        verify(repository).findUnanswered(captor.capture(), any(), any());
        assertThat(captor.getValue().since()).isEqualTo(since);
    }

    // --- day digest ------------------------------------------------------------------------------------------

    private static final LocalDate DAY = LocalDate.of(2026, 3, 15);

    private DayDigest digest(List<EmailRow> rows, Integer maxImportant) {
        when(repository.findDay(any(), any(), any())).thenReturn(rows);
        return service.get(new DayDigestCriteria(DAY, null, maxImportant));
    }

    @Test
    void digestSeparatesImportantOthersSentAndProtected() {
        EmailRow important = withSignals(plain(1), true, false);
        EmailRow newsletterA = withSignals(inbound(2, "news@shop.example", List.of("me@mine.example"), List.of()),
                false, true);
        EmailRow newsletterB = withSignals(inbound(3, "NEWS@shop.example", List.of("me@mine.example"), List.of()),
                false, true);
        EmailRow single = plain(4);
        EmailRow sent = outbound(5, List.of("friend@friend.example"), List.of());
        EmailRow protectedImportant = withSignals(protectedRow(6), true, false);

        DayDigest digest = digest(List.of(important, newsletterA, newsletterB, single, sent, protectedImportant),
                null);

        verify(repository).findDay(DAY, null, ZONE);
        assertThat(digest.date()).isEqualTo(DAY);
        assertThat(digest.totals().received()).isEqualTo(5);
        assertThat(digest.totals().sent()).isEqualTo(1);
        assertThat(digest.totals().important()).isEqualTo(1);
        assertThat(digest.totals().protectedCount()).isEqualTo(1);
        assertThat(digest.important()).singleElement().satisfies(v -> {
            assertThat(v).isInstanceOf(EmailSummary.class);
            assertThat(v.id()).isEqualTo(1);
        });
        assertThat(digest.protectedEmails()).singleElement().extracting(ProtectedEmail::id).isEqualTo(6L);
        assertThat(digest.others()).hasSize(2);
        assertThat(digest.others().get(0).count()).isEqualTo(2);
        assertThat(digest.others().get(0).sender()).containsIgnoringCase("news@shop.example");
        assertThat(digest.others().get(1).count()).isEqualTo(1);
        assertThat(digest.others()).noneMatch(g -> g.sender().contains("bank.example"));
    }

    @Test
    void digestKeepsOnlyMaxImportantButCountsAll() {
        List<EmailRow> rows = List.of(
                withSignals(plain(1), true, false), withSignals(plain(2), true, false),
                withSignals(plain(3), true, false));

        DayDigest digest = digest(rows, 2);

        assertThat(digest.important()).hasSize(2);
        assertThat(digest.totals().important()).isEqualTo(3);
        assertThat(digest.totals().received()).isEqualTo(3);
    }

    @Test
    void digestKeepsTheMostRecentImportantEmailsNewestFirstWhateverTheRepositoryOrder() {
        // plain(id) was received id hours ago, so a higher id is older; the repository returns oldest first.
        List<EmailRow> rows = List.of(
                withSignals(plain(3), true, false), withSignals(plain(1), true, false),
                withSignals(plain(2), true, false));

        DayDigest digest = digest(rows, 2);

        assertThat(digest.important()).extracting(EmailView::id).containsExactly(1L, 2L);
        assertThat(digest.totals().important()).isEqualTo(3);
    }

    @Test
    void digestOfAnEmptyDayIsEmpty() {
        DayDigest digest = digest(List.of(), null);

        assertThat(digest.totals().received()).isZero();
        assertThat(digest.important()).isEmpty();
        assertThat(digest.others()).isEmpty();
        assertThat(digest.protectedEmails()).isEmpty();
    }

    @Test
    void digestNeverEvaluatesImportanceOfAProtectedEmail() {
        ImportancePolicy importance = mock(ImportancePolicy.class);
        MailQueryService strict = new MailQueryService(
                repository, new PrivacyPolicy(List.of("bank.example"), List.of()), importance, CLOCK);
        when(repository.findDay(any(), any(), any())).thenReturn(List.of(withSignals(protectedRow(1), true, false)));

        DayDigest digest = strict.get(new DayDigestCriteria(DAY, null, null));

        assertThat(digest.protectedEmails()).hasSize(1);
        verify(importance, never()).isImportant(any());
    }

    // --- guard: a protected row never leaks through any in-port ------------------------------------------------

    static Stream<Named<Function<MailQueryService, List<EmailView>>>> everyPort() {
        return Stream.of(
                Named.of("search", s -> s.search(anySearch())),
                Named.of("get", s -> s.get(1).stream().toList()),
                Named.of("getThread", s -> s.getThread(1).map(ThreadView::messages).orElseThrow()),
                Named.of("find unanswered", s -> s.find(new UnansweredCriteria(null, null, null, null, null, null))
                        .stream().map(UnansweredItem::email).toList()),
                Named.of("day digest", s -> {
                    DayDigest d = s.get(new DayDigestCriteria(DAY, null, null));
                    List<EmailView> all = new ArrayList<>(d.important());
                    all.addAll(d.protectedEmails());
                    return all;
                }));
    }

    @ParameterizedTest
    @MethodSource("everyPort")
    void aProtectedRowYieldsOnlyAProtectedEmailThroughEveryPort(Function<MailQueryService, List<EmailView>> port) {
        EmailRow row = withSignals(protectedRow(1), true, false);
        when(repository.search(any(), any())).thenReturn(List.of(row));
        when(repository.findEmail(1)).thenReturn(Optional.of(row));
        when(repository.findThread(eq(1L), anyInt())).thenReturn(List.of(row));
        when(repository.findUnanswered(any(), any(), any())).thenReturn(List.of(row));
        when(repository.findDay(any(), any(), any())).thenReturn(List.of(row));

        List<EmailView> views = port.apply(service);

        assertThat(views).isNotEmpty().allMatch(v -> v instanceof ProtectedEmail);
        verify(repository, never()).findAttachments(anyLong());
    }
}
