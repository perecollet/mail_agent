package dev.perecollet.mailagent.sync.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.perecollet.mailagent.sync.application.port.out.EmailStore;
import dev.perecollet.mailagent.sync.application.port.out.MailServerException;
import dev.perecollet.mailagent.sync.application.port.out.MailServerReader;
import dev.perecollet.mailagent.sync.application.port.out.MailboxSession;
import dev.perecollet.mailagent.sync.application.port.out.SyncStateRepository;
import dev.perecollet.mailagent.sync.domain.EmailRecord;
import dev.perecollet.mailagent.sync.domain.FetchedMessage;
import dev.perecollet.mailagent.sync.domain.FolderCursor;
import dev.perecollet.mailagent.sync.domain.FolderRef;
import dev.perecollet.mailagent.sync.domain.FolderRole;
import dev.perecollet.mailagent.sync.domain.HtmlTextConverter;
import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.MailboxStatus;
import dev.perecollet.mailagent.sync.domain.MessageNormalizer;
import dev.perecollet.mailagent.sync.domain.OwnAddresses;
import dev.perecollet.mailagent.sync.domain.SyncKind;
import dev.perecollet.mailagent.sync.domain.SyncRunResult;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class MailboxSyncServiceTest {

    private static final String ACCOUNT_ID = "gmail";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-20T10:00:00Z"), ZoneId.of("Europe/Madrid"));
    private static final LocalDate SIX_MONTHS_AGO = LocalDate.of(2026, 5, 20);
    private static final FolderRef INBOX = new FolderRef("INBOX", FolderRole.INBOX);
    private static final FolderRef SENT = new FolderRef("Sent", FolderRole.SENT);
    private static final MailAccount ACCOUNT = new MailAccount(ACCOUNT_ID, "imap.example.org", 993, true, "user",
            "not-a-secret", List.of("me@example.org"), List.of("INBOX", "\\Sent"));

    private static final HtmlTextConverter PLAIN_HTML = new HtmlTextConverter() {
        @Override
        public String toText(String html) {
            return html;
        }

        @Override
        public String toTextWithoutQuotes(String html) {
            return html;
        }
    };

    @Mock
    private MailServerReader mailServer;
    @Mock
    private MailboxSession session;
    @Mock
    private EmailStore emailStore;
    @Mock
    private SyncStateRepository syncState;

    private MailboxSyncService service;

    @BeforeEach
    void setUp() {
        var normalizer = new MessageNormalizer(new OwnAddresses(List.of("me@example.org")), PLAIN_HTML, 100_000);
        var settings = new SyncSettings(50, Period.ofMonths(6), 100_000, 10L * 1024 * 1024);
        service = new MailboxSyncService(mailServer, emailStore, syncState, normalizer, settings, CLOCK);
        when(mailServer.open(ACCOUNT)).thenReturn(session);
    }

    @Test
    void firstSyncInitializesTheCursorAndImportsTheInitialWindow() {
        folders(INBOX);
        FolderCursor stored = FolderCursor.uninitialized(7L, ACCOUNT_ID, INBOX);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenReturn(stored);
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 13L, 3));
        when(session.uidsSince(INBOX, SIX_MONTHS_AGO)).thenReturn(List.of(10L, 11L, 12L));
        serveFetchedMessages();

        List<SyncRunResult> results = service.syncAccount(ACCOUNT);

        var order = inOrder(syncState, emailStore);
        order.verify(syncState).save(stored.resetTo(300L));
        order.verify(emailStore).storeBatch(anyList(), eq(cursor(INBOX, 7L, 300L, 12L)));
        verify(syncState).save(any());
        assertThat(storedUids()).containsExactly(List.of(10L, 11L, 12L));
        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.succeeded()).isTrue();
            assertThat(result.kind()).isEqualTo(SyncKind.INCREMENTAL);
            assertThat(result.folderId()).isEqualTo(7L);
            assertThat(result.messagesFetched()).isEqualTo(3);
        });
        verify(syncState).recordRun(results.getFirst());
        verify(session).close();
    }

    @Test
    void normalizesMessagesWithTheFolderIdentity() {
        folders(INBOX);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenReturn(cursor(INBOX, 7L, 300L, 12L));
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 14L, 4));
        when(session.uidsAfter(INBOX, 12L)).thenReturn(List.of(13L));
        serveFetchedMessages();

        service.syncAccount(ACCOUNT);

        EmailRecord record = storedBatches().getFirst().getFirst();
        assertThat(record.accountId()).isEqualTo(ACCOUNT_ID);
        assertThat(record.folderId()).isEqualTo(7L);
        assertThat(record.uidValidity()).isEqualTo(300L);
        assertThat(record.uid()).isEqualTo(13L);
    }

    @Test
    void incrementalSyncFetchesOnlyUidsAboveTheCursorInOrder() {
        folders(INBOX);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenReturn(cursor(INBOX, 7L, 300L, 12L));
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 16L, 5));
        when(session.uidsAfter(INBOX, 12L)).thenReturn(List.of(12L, 15L, 13L, 15L, 9L));
        serveFetchedMessages();

        service.syncAccount(ACCOUNT);

        verify(session, never()).uidsSince(any(), any());
        verify(session).fetch(INBOX, List.of(13L, 15L));
        verify(emailStore).storeBatch(anyList(), eq(cursor(INBOX, 7L, 300L, 15L)));
    }

    @Test
    void emptyFolderSkipsTheSearch() {
        folders(INBOX);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenReturn(FolderCursor.uninitialized(7L, ACCOUNT_ID, INBOX));
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 1L, 0));

        List<SyncRunResult> results = service.syncAccount(ACCOUNT);

        verify(session, never()).uidsSince(any(), any());
        verify(session, never()).uidsAfter(any(), anyLong());
        verify(session, never()).fetch(any(), anyList());
        verify(syncState).save(cursor(INBOX, 7L, 300L, 0L));
        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.succeeded()).isTrue();
            assertThat(result.messagesFetched()).isZero();
        });
    }

    @Test
    void uidValidityChangeResetsTheFolderAndImportsItAgain() {
        folders(INBOX);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenReturn(cursor(INBOX, 7L, 300L, 40L));
        when(session.status(INBOX)).thenReturn(new MailboxStatus(301L, 6L, 5));
        when(session.uidsSince(INBOX, SIX_MONTHS_AGO)).thenReturn(List.of(1L, 2L, 3L, 4L, 5L));
        serveFetchedMessages();

        service.syncAccount(ACCOUNT);

        var order = inOrder(emailStore);
        order.verify(emailStore).resetFolder(cursor(INBOX, 7L, 301L, 0L));
        order.verify(emailStore).storeBatch(anyList(), eq(cursor(INBOX, 7L, 301L, 5L)));
        verify(session, never()).uidsAfter(any(), anyLong());
        assertThat(storedBatches().getFirst()).allSatisfy(record -> assertThat(record.uidValidity()).isEqualTo(301L));
    }

    @Test
    void storesEachBatchWithTheCursorAdvancedPastIt() {
        folders(INBOX);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenReturn(cursor(INBOX, 7L, 300L, 0L));
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 121L, 120));
        when(session.uidsSince(INBOX, SIX_MONTHS_AGO)).thenReturn(uids(1, 120));
        serveFetchedMessages();

        List<SyncRunResult> results = service.syncAccount(ACCOUNT);

        var order = inOrder(emailStore);
        order.verify(emailStore).storeBatch(anyList(), eq(cursor(INBOX, 7L, 300L, 50L)));
        order.verify(emailStore).storeBatch(anyList(), eq(cursor(INBOX, 7L, 300L, 100L)));
        order.verify(emailStore).storeBatch(anyList(), eq(cursor(INBOX, 7L, 300L, 120L)));
        assertThat(storedUids()).containsExactly(uids(1, 50), uids(51, 100), uids(101, 120));
        assertThat(results.getFirst().messagesFetched()).isEqualTo(120);
    }

    @Test
    void jumpsToUidNextMinusOneAfterASuccessfulPass() {
        folders(INBOX);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenReturn(cursor(INBOX, 7L, 300L, 12L));
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 40L, 20));
        when(session.uidsAfter(INBOX, 12L)).thenReturn(List.of(20L));
        serveFetchedMessages();

        service.syncAccount(ACCOUNT);

        var order = inOrder(emailStore, syncState);
        order.verify(emailStore).storeBatch(anyList(), eq(cursor(INBOX, 7L, 300L, 20L)));
        order.verify(syncState).save(cursor(INBOX, 7L, 300L, 39L));
    }

    @Test
    void keepsTheCursorWhenTheServerDoesNotReportUidNext() {
        folders(INBOX);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenReturn(cursor(INBOX, 7L, 300L, 12L));
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, null, 20));
        when(session.uidsAfter(INBOX, 12L)).thenReturn(List.of());

        service.syncAccount(ACCOUNT);

        verify(syncState, never()).save(any());
    }

    @Test
    void reRunWithNothingNewStoresNothingAndKeepsTheCursor() {
        folders(INBOX);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenReturn(cursor(INBOX, 7L, 300L, 12L));
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 13L, 3));
        // Servers answer UID FETCH 13:* with the last message even when its UID is 12.
        when(session.uidsAfter(INBOX, 12L)).thenReturn(List.of(12L));

        List<SyncRunResult> results = service.syncAccount(ACCOUNT);

        verify(session, never()).fetch(any(), anyList());
        verify(emailStore, never()).storeBatch(anyList(), any());
        verify(syncState, never()).save(any());
        assertThat(results.getFirst().succeeded()).isTrue();
        assertThat(results.getFirst().messagesFetched()).isZero();
    }

    @Test
    void advancesPastMessagesThatVanishedBeforeTheFetch() {
        folders(INBOX);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenReturn(cursor(INBOX, 7L, 300L, 12L));
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, null, 3));
        when(session.uidsAfter(INBOX, 12L)).thenReturn(List.of(13L, 14L));
        when(session.fetch(INBOX, List.of(13L, 14L))).thenReturn(List.of(message(13L)));

        List<SyncRunResult> results = service.syncAccount(ACCOUNT);

        verify(emailStore).storeBatch(anyList(), eq(cursor(INBOX, 7L, 300L, 14L)));
        assertThat(results.getFirst().messagesFetched()).isEqualTo(1);
    }

    @Test
    void failureMidBatchKeepsEarlierBatchesAndDoesNotStopTheNextFolder() {
        folders(INBOX, SENT);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenReturn(cursor(INBOX, 7L, 300L, 0L));
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 200L, 120));
        when(session.uidsSince(INBOX, SIX_MONTHS_AGO)).thenReturn(uids(1, 120));
        when(syncState.loadOrCreate(ACCOUNT_ID, SENT)).thenReturn(cursor(SENT, 8L, 500L, 3L));
        when(session.status(SENT)).thenReturn(new MailboxStatus(500L, null, 4));
        when(session.uidsAfter(SENT, 3L)).thenReturn(List.of(4L));
        serveFetchedMessages();
        when(session.fetch(INBOX, uids(51, 100))).thenThrow(new MailServerException("Connection reset"));

        List<SyncRunResult> results = service.syncAccount(ACCOUNT);

        verify(emailStore).storeBatch(anyList(), eq(cursor(INBOX, 7L, 300L, 50L)));
        verify(emailStore, never()).storeBatch(anyList(), eq(cursor(INBOX, 7L, 300L, 120L)));
        verify(syncState, never()).save(cursor(INBOX, 7L, 300L, 199L));
        verify(emailStore).storeBatch(anyList(), eq(cursor(SENT, 8L, 500L, 4L)));
        assertThat(results).hasSize(2);
        assertThat(results.get(0)).satisfies(result -> {
            assertThat(result.succeeded()).isFalse();
            assertThat(result.folderId()).isEqualTo(7L);
            assertThat(result.messagesFetched()).isEqualTo(50);
            assertThat(result.errorMessage()).isEqualTo("MailServerException: Connection reset");
        });
        assertThat(results.get(1).succeeded()).isTrue();
        verify(syncState).recordRun(results.get(0));
        verify(syncState).recordRun(results.get(1));
    }

    @Test
    void folderThatCannotBeRegisteredIsSkipped() {
        folders(INBOX, SENT);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenThrow(new IllegalStateException("database down"));
        when(syncState.loadOrCreate(ACCOUNT_ID, SENT)).thenReturn(cursor(SENT, 8L, 500L, 3L));
        when(session.status(SENT)).thenReturn(new MailboxStatus(500L, null, 3));
        when(session.uidsAfter(SENT, 3L)).thenReturn(List.of());

        List<SyncRunResult> results = service.syncAccount(ACCOUNT);

        assertThat(results).singleElement().satisfies(result -> assertThat(result.folderId()).isEqualTo(8L));
        verify(session, never()).status(INBOX);
    }

    @Test
    void failureToRecordARunDoesNotStopTheNextFolder() {
        folders(INBOX, SENT);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenReturn(cursor(INBOX, 7L, 300L, 3L));
        when(syncState.loadOrCreate(ACCOUNT_ID, SENT)).thenReturn(cursor(SENT, 8L, 500L, 3L));
        when(session.status(any())).thenReturn(new MailboxStatus(300L, null, 3), new MailboxStatus(500L, null, 3));
        when(session.uidsAfter(any(), eq(3L))).thenReturn(List.of());
        doThrow(new IllegalStateException("database down")).doNothing().when(syncState).recordRun(any());

        List<SyncRunResult> results = service.syncAccount(ACCOUNT);

        assertThat(results).hasSize(2);
        verify(syncState, times(2)).recordRun(any());
    }

    @Test
    void neverMovesTheCursorBackToUidNextMinusOne() {
        folders(INBOX);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenReturn(cursor(INBOX, 7L, 300L, 50L));
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 20L, 3));
        when(session.uidsAfter(INBOX, 50L)).thenReturn(List.of());

        List<SyncRunResult> results = service.syncAccount(ACCOUNT);

        verify(syncState, never()).save(any());
        assertThat(results.getFirst().succeeded()).isTrue();
    }

    @Test
    void firstSyncWithNothingInTheWindowJumpsToUidNextMinusOne() {
        folders(INBOX);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenReturn(FolderCursor.uninitialized(7L, ACCOUNT_ID, INBOX));
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 90L, 80));
        when(session.uidsSince(INBOX, SIX_MONTHS_AGO)).thenReturn(List.of());

        service.syncAccount(ACCOUNT);

        var order = inOrder(syncState);
        order.verify(syncState).save(cursor(INBOX, 7L, 300L, 0L));
        order.verify(syncState).save(cursor(INBOX, 7L, 300L, 89L));
        verify(emailStore, never()).storeBatch(anyList(), any());
    }

    @Test
    void uidValidityChangeOnAnEmptyFolderResetsItWithoutFetching() {
        folders(INBOX);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenReturn(cursor(INBOX, 7L, 300L, 40L));
        when(session.status(INBOX)).thenReturn(new MailboxStatus(301L, 1L, 0));

        service.syncAccount(ACCOUNT);

        verify(emailStore).resetFolder(cursor(INBOX, 7L, 301L, 0L));
        verify(session, never()).fetch(any(), anyList());
        verify(syncState, never()).save(any());
    }

    @Test
    void failedResetStoresNothingAndDoesNotStopTheNextFolder() {
        folders(INBOX, SENT);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenReturn(cursor(INBOX, 7L, 300L, 40L));
        when(session.status(INBOX)).thenReturn(new MailboxStatus(301L, 6L, 5));
        when(emailStore.resetFolder(any())).thenThrow(new IllegalStateException("database down"));
        when(syncState.loadOrCreate(ACCOUNT_ID, SENT)).thenReturn(cursor(SENT, 8L, 500L, 3L));
        when(session.status(SENT)).thenReturn(new MailboxStatus(500L, null, 3));
        when(session.uidsAfter(SENT, 3L)).thenReturn(List.of());

        List<SyncRunResult> results = service.syncAccount(ACCOUNT);

        verify(session, never()).uidsSince(any(), any());
        verify(emailStore, never()).storeBatch(anyList(), any());
        assertThat(results).extracting(SyncRunResult::succeeded).containsExactly(false, true);
    }

    @Test
    void failedJumpMarksTheRunFailedButKeepsTheStoredBatches() {
        folders(INBOX);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenReturn(cursor(INBOX, 7L, 300L, 12L));
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 40L, 20));
        when(session.uidsAfter(INBOX, 12L)).thenReturn(List.of(20L));
        serveFetchedMessages();
        doThrow(new IllegalStateException("database down")).when(syncState).save(any());

        List<SyncRunResult> results = service.syncAccount(ACCOUNT);

        verify(emailStore).storeBatch(anyList(), eq(cursor(INBOX, 7L, 300L, 20L)));
        assertThat(results.getFirst().succeeded()).isFalse();
        assertThat(results.getFirst().messagesFetched()).isEqualTo(1);
    }

    @Test
    void truncatesLongErrorMessages() {
        folders(INBOX);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenReturn(cursor(INBOX, 7L, 300L, 12L));
        when(session.status(INBOX)).thenThrow(new MailServerException("x".repeat(5000)));

        List<SyncRunResult> results = service.syncAccount(ACCOUNT);

        assertThat(results.getFirst().errorMessage()).hasSize(1000).startsWith("MailServerException: xxx");
    }

    @Test
    void failureToCloseTheSessionKeepsTheResults() {
        folders(INBOX);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenReturn(cursor(INBOX, 7L, 300L, 12L));
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, null, 3));
        when(session.uidsAfter(INBOX, 12L)).thenReturn(List.of());
        doThrow(new MailServerException("logout failed")).when(session).close();

        assertThat(service.syncAccount(ACCOUNT)).hasSize(1);
    }

    @Test
    void accountThatCannotBeOpenedRecordsNothing() {
        when(mailServer.open(ACCOUNT)).thenThrow(new MailServerException("Authentication failed"));

        assertThatExceptionOfType(MailServerException.class).isThrownBy(() -> service.syncAccount(ACCOUNT));

        verifyNoInteractions(syncState, emailStore);
    }

    private void folders(FolderRef... folders) {
        when(session.resolveFolders(ACCOUNT.folders())).thenReturn(List.of(folders));
    }

    private void serveFetchedMessages() {
        when(session.fetch(any(), anyList())).thenAnswer(invocation -> {
            List<Long> requested = invocation.getArgument(1);
            return requested.stream().map(MailboxSyncServiceTest::message).toList();
        });
    }

    private List<List<EmailRecord>> storedBatches() {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<EmailRecord>> batches = ArgumentCaptor.forClass(List.class);
        verify(emailStore, atLeastOnce()).storeBatch(batches.capture(), any());
        return batches.getAllValues();
    }

    private List<List<Long>> storedUids() {
        return storedBatches().stream()
                .map(batch -> batch.stream().map(EmailRecord::uid).toList())
                .toList();
    }

    private static FolderCursor cursor(FolderRef folder, long folderId, long uidValidity, long lastUid) {
        return new FolderCursor(folderId, ACCOUNT_ID, folder, uidValidity, lastUid);
    }

    private static List<Long> uids(long from, long to) {
        return LongStream.rangeClosed(from, to).boxed().toList();
    }

    private static FetchedMessage message(long uid) {
        return new FetchedMessage(uid, Instant.parse("2026-11-19T08:00:00Z"), null, null, null, null,
                "sender@example.com", null, List.of("me@example.org"), List.of(), "Subject " + uid,
                false, false, false, "Body " + uid, null, List.of());
    }
}
