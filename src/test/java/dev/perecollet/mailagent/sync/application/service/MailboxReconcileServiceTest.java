package dev.perecollet.mailagent.sync.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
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
import dev.perecollet.mailagent.sync.domain.FolderCursor;
import dev.perecollet.mailagent.sync.domain.FolderRef;
import dev.perecollet.mailagent.sync.domain.FolderRole;
import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.MailboxStatus;
import dev.perecollet.mailagent.sync.domain.SyncFailureReason;
import dev.perecollet.mailagent.sync.domain.SyncKind;
import dev.perecollet.mailagent.sync.domain.SyncRunResult;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class MailboxReconcileServiceTest {

    private static final String ACCOUNT_ID = "gmail";
    private static final Instant NOW = Instant.parse("2026-11-20T04:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final FolderRef INBOX = new FolderRef("INBOX", FolderRole.INBOX);
    private static final FolderRef SENT = new FolderRef("Sent", FolderRole.SENT);
    private static final MailAccount ACCOUNT = new MailAccount(ACCOUNT_ID, "imap.example.invalid", 993, true,
            "user@example.invalid", "not-a-secret", List.of("user@example.invalid"), List.of("INBOX", "\\Sent"));

    @Mock
    private MailServerReader mailServer;
    @Mock
    private MailboxSession session;
    @Mock
    private EmailStore emailStore;
    @Mock
    private SyncStateRepository syncState;

    private final RecordingSyncMetrics metrics = new RecordingSyncMetrics();
    private MailboxReconcileService service;

    @BeforeEach
    void setUp() {
        service = new MailboxReconcileService(mailServer, emailStore, syncState, metrics, CLOCK);
        when(mailServer.open(ACCOUNT)).thenReturn(session);
    }

    @Test
    void marksTheStoredEmailsThatAreNoLongerOnTheServer() {
        folders(INBOX);
        stored(INBOX, 7L, 300L, 5);
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 20L, 3));
        when(session.allUids(INBOX)).thenReturn(List.of(1L, 3L, 4L));
        when(emailStore.liveUids(7L, 300L)).thenReturn(List.of(1L, 2L, 3L, 5L));
        when(emailStore.markDeleted(7L, 300L, List.of(2L, 5L), NOW)).thenReturn(2);

        List<SyncRunResult> results = service.reconcileAccount(ACCOUNT);

        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.kind()).isEqualTo(SyncKind.RECONCILE);
            assertThat(result.succeeded()).isTrue();
            assertThat(result.folderId()).isEqualTo(7L);
            assertThat(result.messagesFetched()).isEqualTo(3);
            assertThat(result.messagesUpdated()).isEqualTo(2);
        });
        verify(syncState).recordRun(results.getFirst());
        verify(session).close();
    }

    @Test
    void doesNotMarkAnythingWhenEveryStoredEmailIsStillOnTheServer() {
        folders(INBOX);
        stored(INBOX, 7L, 300L, 5);
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 20L, 3));
        // The server also has messages the index has not seen yet: they are not this job's business.
        when(session.allUids(INBOX)).thenReturn(List.of(1L, 2L, 3L, 9L));
        when(emailStore.liveUids(7L, 300L)).thenReturn(List.of(1L, 2L, 3L));

        List<SyncRunResult> results = service.reconcileAccount(ACCOUNT);

        verify(emailStore, never()).markDeleted(anyLong(), anyLong(), anyCollection(), any());
        assertThat(results.getFirst()).satisfies(result -> {
            assertThat(result.succeeded()).isTrue();
            assertThat(result.messagesFetched()).isEqualTo(4);
            assertThat(result.messagesUpdated()).isZero();
        });
    }

    @Test
    void anEmptyServerListForANonEmptyFolderFailsTheRunAndMarksNothing() {
        folders(INBOX);
        stored(INBOX, 7L, 300L, 5);
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 20L, 3));
        when(session.allUids(INBOX)).thenReturn(List.of());

        List<SyncRunResult> results = service.reconcileAccount(ACCOUNT);

        verify(emailStore, never()).markDeleted(anyLong(), anyLong(), anyCollection(), any());
        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.kind()).isEqualTo(SyncKind.RECONCILE);
            assertThat(result.succeeded()).isFalse();
            assertThat(result.messagesFetched()).isZero();
            assertThat(result.errorMessage()).isNotBlank();
        });
        verify(syncState).recordRun(results.getFirst());
    }

    @Test
    void aListingClearlyShorterThanTheMessageCountFailsTheRunAndMarksNothing() {
        folders(INBOX);
        stored(INBOX, 7L, 300L, 100);
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 101L, 100));
        when(session.allUids(INBOX)).thenReturn(uids(1, 60));

        List<SyncRunResult> results = service.reconcileAccount(ACCOUNT);

        verify(emailStore, never()).markDeleted(anyLong(), anyLong(), anyCollection(), any());
        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.kind()).isEqualTo(SyncKind.RECONCILE);
            assertThat(result.succeeded()).isFalse();
            assertThat(result.messagesUpdated()).isZero();
            assertThat(result.errorMessage()).isNotBlank();
        });
        verify(syncState).recordRun(results.getFirst());
    }

    @Test
    void aSmallShortfallStillPassesAndMarksTheMissingEmail() {
        folders(INBOX);
        stored(INBOX, 7L, 300L, 100);
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 101L, 100));
        when(session.allUids(INBOX)).thenReturn(uids(1, 99));
        when(emailStore.liveUids(7L, 300L)).thenReturn(uids(1, 100));
        when(emailStore.markDeleted(7L, 300L, List.of(100L), NOW)).thenReturn(1);

        List<SyncRunResult> results = service.reconcileAccount(ACCOUNT);

        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.succeeded()).isTrue();
            assertThat(result.messagesFetched()).isEqualTo(99);
            assertThat(result.messagesUpdated()).isOne();
        });
    }

    @Test
    void theShortfallThresholdIsFivePercentOfTheMessageCount() {
        folders(INBOX);
        stored(INBOX, 7L, 300L, 100);
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 101L, 100));
        when(emailStore.liveUids(7L, 300L)).thenReturn(uids(1, 100));
        when(session.allUids(INBOX)).thenReturn(uids(1, 95), uids(1, 94));

        // Exactly 5% below the count is tolerated; one more missing UID is not.
        assertThat(service.reconcileAccount(ACCOUNT)).singleElement()
                .satisfies(result -> assertThat(result.succeeded()).isTrue());
        assertThat(service.reconcileAccount(ACCOUNT)).singleElement()
                .satisfies(result -> assertThat(result.succeeded()).isFalse());
    }

    @Test
    void anEmptyServerListForAnEmptyFolderMarksEverythingStoredAsDeleted() {
        folders(INBOX);
        stored(INBOX, 7L, 300L, 5);
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 20L, 0));
        when(session.allUids(INBOX)).thenReturn(List.of());
        when(emailStore.liveUids(7L, 300L)).thenReturn(List.of(1L, 2L));
        when(emailStore.markDeleted(7L, 300L, List.of(1L, 2L), NOW)).thenReturn(2);

        List<SyncRunResult> results = service.reconcileAccount(ACCOUNT);

        assertThat(results.getFirst().succeeded()).isTrue();
        assertThat(results.getFirst().messagesUpdated()).isEqualTo(2);
    }

    @Test
    void skipsAFolderNeverSynchronizedWithoutARunOrServerCalls() {
        folders(INBOX);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenReturn(FolderCursor.uninitialized(7L, ACCOUNT_ID, INBOX));

        List<SyncRunResult> results = service.reconcileAccount(ACCOUNT);

        assertThat(results).isEmpty();
        verify(session, never()).status(any());
        verify(session, never()).allUids(any());
        verify(syncState, never()).recordRun(any());
        verifyNoInteractions(emailStore);
    }

    @Test
    void skipsAFolderWhoseUidValidityChangedWithoutARun() {
        folders(INBOX);
        stored(INBOX, 7L, 300L, 5);
        when(session.status(INBOX)).thenReturn(new MailboxStatus(301L, 3L, 2));

        List<SyncRunResult> results = service.reconcileAccount(ACCOUNT);

        assertThat(results).isEmpty();
        verify(session, never()).allUids(any());
        verify(emailStore, never()).markDeleted(anyLong(), anyLong(), anyCollection(), any());
        verify(syncState, never()).recordRun(any());
    }

    @Test
    void aFailingFolderBecomesAFailedRunAndTheNextFolderIsStillReconciled() {
        folders(INBOX, SENT);
        stored(INBOX, 7L, 300L, 5);
        stored(SENT, 8L, 500L, 2);
        when(session.status(INBOX)).thenThrow(new MailServerException("Connection reset"));
        when(session.status(SENT)).thenReturn(new MailboxStatus(500L, 5L, 2));
        when(session.allUids(SENT)).thenReturn(List.of(1L, 2L));
        when(emailStore.liveUids(8L, 500L)).thenReturn(List.of(1L, 2L));

        List<SyncRunResult> results = service.reconcileAccount(ACCOUNT);

        assertThat(results)
                .extracting(SyncRunResult::folderId, SyncRunResult::succeeded)
                .containsExactly(tuple(7L, false), tuple(8L, true));
        assertThat(results.get(0).errorMessage()).isEqualTo("MailServerException: Connection reset");
        verify(syncState, times(2)).recordRun(any());
    }

    @Test
    void aDatabaseFailureWhileMarkingFailsOnlyThatFolder() {
        folders(INBOX);
        stored(INBOX, 7L, 300L, 5);
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 20L, 1));
        when(session.allUids(INBOX)).thenReturn(List.of(1L));
        when(emailStore.liveUids(7L, 300L)).thenReturn(List.of(1L, 2L));
        when(emailStore.markDeleted(anyLong(), anyLong(), anyCollection(), any()))
                .thenThrow(new IllegalStateException("database down"));

        List<SyncRunResult> results = service.reconcileAccount(ACCOUNT);

        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.succeeded()).isFalse();
            assertThat(result.messagesFetched()).isOne();
            assertThat(result.errorMessage()).isEqualTo("IllegalStateException: database down");
        });
    }

    @Test
    void aFolderThatCannotBeRegisteredIsSkipped() {
        folders(INBOX, SENT);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenThrow(new IllegalStateException("database down"));
        stored(SENT, 8L, 500L, 2);
        when(session.status(SENT)).thenReturn(new MailboxStatus(500L, 5L, 1));
        when(session.allUids(SENT)).thenReturn(List.of(1L));
        when(emailStore.liveUids(8L, 500L)).thenReturn(List.of(1L));

        assertThat(service.reconcileAccount(ACCOUNT)).singleElement()
                .satisfies(result -> assertThat(result.folderId()).isEqualTo(8L));
        verify(session, never()).status(INBOX);
    }

    @Test
    void failureToRecordARunDoesNotStopTheNextFolder() {
        folders(INBOX, SENT);
        stored(INBOX, 7L, 300L, 5);
        stored(SENT, 8L, 500L, 2);
        when(session.status(any())).thenReturn(new MailboxStatus(300L, 5L, 1), new MailboxStatus(500L, 5L, 1));
        when(session.allUids(any())).thenReturn(List.of(1L));
        when(emailStore.liveUids(anyLong(), anyLong())).thenReturn(List.of(1L));
        doThrow(new IllegalStateException("database down")).doNothing().when(syncState).recordRun(any());

        assertThat(service.reconcileAccount(ACCOUNT)).hasSize(2);
        verify(syncState, times(2)).recordRun(any());
    }

    @Test
    void theSessionIsClosedEvenWhenAFolderListingFails() {
        when(session.resolveFolders(ACCOUNT.folders())).thenThrow(new MailServerException("LIST failed"));

        assertThatExceptionOfType(MailServerException.class).isThrownBy(() -> service.reconcileAccount(ACCOUNT));

        verify(session).close();
    }

    @Test
    void failureToCloseTheSessionKeepsTheResults() {
        folders(INBOX);
        stored(INBOX, 7L, 300L, 5);
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 5L, 1));
        when(session.allUids(INBOX)).thenReturn(List.of(1L));
        when(emailStore.liveUids(7L, 300L)).thenReturn(List.of(1L));
        doThrow(new MailServerException("logout failed")).when(session).close();

        assertThat(service.reconcileAccount(ACCOUNT)).hasSize(1);
    }

    @Test
    void accountThatCannotBeOpenedRecordsNothing() {
        when(mailServer.open(ACCOUNT)).thenThrow(new MailServerException("Authentication failed"));

        assertThatExceptionOfType(MailServerException.class).isThrownBy(() -> service.reconcileAccount(ACCOUNT));

        verifyNoInteractions(syncState, emailStore);
    }

    @Test
    void neverWritesTheCursorOrRunsAnIncrementalPass() {
        folders(INBOX);
        stored(INBOX, 7L, 300L, 5);
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 5L, 1));
        when(session.allUids(INBOX)).thenReturn(List.of(1L));
        when(emailStore.liveUids(7L, 300L)).thenReturn(List.of(1L));

        service.reconcileAccount(ACCOUNT);

        verify(syncState, never()).save(any());
        verify(session, never()).fetch(any(), any());
        verify(emailStore, never()).storeBatch(any(), any());
        verify(emailStore, never()).resetFolder(any());
        var order = inOrder(session);
        order.verify(session).allUids(INBOX);
        order.verify(session).close();
        verify(emailStore, never()).updateFlags(eq(7L), anyLong(), any(), any());
    }

    // --- Folders the server no longer lists (design §5.4) ---

    private static final FolderRef ARCHIVE = new FolderRef("Archive", FolderRole.OTHER);

    @Test
    void aStoredFolderMissingFromTheServerIsCountedButNothingIsMarkedBeforeTheThreshold() {
        folders(INBOX);
        reconcilesInboxWithNothingGone();
        storedFolders(cursor(INBOX, 7L), cursor(ARCHIVE, 9L));
        when(session.folderNames()).thenReturn(List.of("INBOX", "Sent"));
        when(syncState.recordFolderMiss(9L)).thenReturn(MailboxReconcileService.MISSES_BEFORE_DELETION - 1);

        List<SyncRunResult> results = service.reconcileAccount(ACCOUNT);

        verify(syncState).recordFolderMiss(9L);
        verify(syncState, never()).recordFolderMiss(7L);
        verify(emailStore, never()).liveUids(eq(9L), anyLong());
        verify(emailStore, never()).markDeleted(anyLong(), anyLong(), anyCollection(), any());
        assertThat(results).extracting(SyncRunResult::folderId).containsExactly(7L);
    }

    @Test
    void aStoredFolderMissingForThreeReconciliationsInARowHasItsLiveEmailsMarkedDeleted() {
        folders(INBOX);
        reconcilesInboxWithNothingGone();
        storedFolders(cursor(INBOX, 7L), cursor(ARCHIVE, 9L));
        when(session.folderNames()).thenReturn(List.of("INBOX"));
        when(syncState.recordFolderMiss(9L)).thenReturn(MailboxReconcileService.MISSES_BEFORE_DELETION);
        when(emailStore.liveUids(9L, 300L)).thenReturn(List.of(4L, 8L));
        when(emailStore.markDeleted(9L, 300L, List.of(4L, 8L), NOW)).thenReturn(2);

        List<SyncRunResult> results = service.reconcileAccount(ACCOUNT);

        assertThat(results).hasSize(2);
        assertThat(results.get(1)).satisfies(result -> {
            assertThat(result.folderId()).isEqualTo(9L);
            assertThat(result.kind()).isEqualTo(SyncKind.RECONCILE);
            assertThat(result.succeeded()).isTrue();
            assertThat(result.messagesFetched()).isZero();
            assertThat(result.messagesUpdated()).isEqualTo(2);
        });
        verify(syncState).recordRun(results.get(1));
    }

    @Test
    void aMissingFolderWithNoLiveEmailLeftRecordsNoRun() {
        folders(INBOX);
        reconcilesInboxWithNothingGone();
        storedFolders(cursor(ARCHIVE, 9L));
        when(session.folderNames()).thenReturn(List.of("INBOX"));
        when(syncState.recordFolderMiss(9L)).thenReturn(MailboxReconcileService.MISSES_BEFORE_DELETION + 5);
        when(emailStore.liveUids(9L, 300L)).thenReturn(List.of());

        List<SyncRunResult> results = service.reconcileAccount(ACCOUNT);

        assertThat(results).extracting(SyncRunResult::folderId).containsExactly(7L);
        verify(emailStore, never()).markDeleted(anyLong(), anyLong(), anyCollection(), any());
    }

    @Test
    void aStoredFolderStillOnTheServerButNoLongerConfiguredHasItsMissesClearedAndIsNotTouched() {
        folders(INBOX);
        reconcilesInboxWithNothingGone();
        storedFolders(cursor(INBOX, 7L), cursor(ARCHIVE, 9L));
        when(session.folderNames()).thenReturn(List.of("INBOX", "Archive"));

        service.reconcileAccount(ACCOUNT);

        verify(syncState).clearFolderMisses(9L);
        verify(syncState, never()).recordFolderMiss(anyLong());
        verify(emailStore, never()).liveUids(eq(9L), anyLong());
    }

    @Test
    void aFailedFolderListingCountsNoMissAndMarksNothing() {
        folders(INBOX);
        reconcilesInboxWithNothingGone();
        storedFolders(cursor(ARCHIVE, 9L));
        when(session.folderNames()).thenThrow(new MailServerException("LIST failed"));

        List<SyncRunResult> results = service.reconcileAccount(ACCOUNT);

        verify(syncState, never()).recordFolderMiss(anyLong());
        verify(syncState, never()).clearFolderMisses(anyLong());
        verify(emailStore, never()).markDeleted(anyLong(), anyLong(), anyCollection(), any());
        assertThat(results).extracting(SyncRunResult::folderId).containsExactly(7L);
        verify(session).close();
    }

    @Test
    void anEmptyFolderListingCountsNoMissAndMarksNothing() {
        folders(INBOX);
        reconcilesInboxWithNothingGone();
        storedFolders(cursor(ARCHIVE, 9L));
        when(session.folderNames()).thenReturn(List.of());

        service.reconcileAccount(ACCOUNT);

        verify(syncState, never()).recordFolderMiss(anyLong());
        verify(emailStore, never()).markDeleted(anyLong(), anyLong(), anyCollection(), any());
    }

    @Test
    void aFolderListingWithoutAFolderResolvedInTheSameRunCountsNoMiss() {
        folders(INBOX);
        reconcilesInboxWithNothingGone();
        storedFolders(cursor(ARCHIVE, 9L));
        when(session.folderNames()).thenReturn(List.of("Sent"));

        service.reconcileAccount(ACCOUNT);

        verify(syncState, never()).recordFolderMiss(anyLong());
        verify(syncState, never()).clearFolderMisses(anyLong());
        verify(emailStore, never()).markDeleted(anyLong(), anyLong(), anyCollection(), any());
    }

    @Test
    void foldersAlreadyReconciledOrNeverSynchronizedDoNotTriggerAFolderListing() {
        folders(INBOX);
        reconcilesInboxWithNothingGone();
        storedFolders(cursor(INBOX, 7L), FolderCursor.uninitialized(9L, ACCOUNT_ID, ARCHIVE));

        service.reconcileAccount(ACCOUNT);

        verify(session, never()).folderNames();
        verify(syncState, never()).recordFolderMiss(anyLong());
    }

    @Test
    void anEmptyConfiguredResolutionStillCountsMissingFolders() {
        // Every configured folder is gone: the folders still listed prove the listing itself is not empty.
        folders();
        storedFolders(cursor(INBOX, 7L));
        when(session.folderNames()).thenReturn(List.of("Other"));
        when(syncState.recordFolderMiss(7L)).thenReturn(1);

        assertThat(service.reconcileAccount(ACCOUNT)).isEmpty();

        verify(syncState).recordFolderMiss(7L);
    }

    @Test
    void aFailureOnOneMissingFolderBecomesAFailedRunAndTheNextIsStillCounted() {
        folders(INBOX);
        reconcilesInboxWithNothingGone();
        FolderRef other = new FolderRef("Other", FolderRole.OTHER);
        storedFolders(cursor(ARCHIVE, 9L), cursor(other, 11L));
        when(session.folderNames()).thenReturn(List.of("INBOX"));
        when(syncState.recordFolderMiss(9L)).thenThrow(new IllegalStateException("database down"));
        when(syncState.recordFolderMiss(11L)).thenReturn(1);

        List<SyncRunResult> results = service.reconcileAccount(ACCOUNT);

        assertThat(results).hasSize(2);
        assertThat(results.get(1)).satisfies(result -> {
            assertThat(result.folderId()).isEqualTo(9L);
            assertThat(result.succeeded()).isFalse();
            assertThat(result.errorMessage()).contains("database down");
        });
        verify(syncState).recordFolderMiss(11L);
    }

    @Test
    void aFailureLoadingTheStoredFoldersKeepsTheConfiguredFoldersResults() {
        folders(INBOX);
        reconcilesInboxWithNothingGone();
        when(syncState.storedFolders(ACCOUNT_ID)).thenThrow(new IllegalStateException("database down"));

        assertThat(service.reconcileAccount(ACCOUNT)).hasSize(1);

        verify(session, never()).folderNames();
    }

    // --- metrics (design §14) ---

    @Test
    void aSuccessfulFolderReconciliationReportsTheEmailsMarkedDeleted() {
        folders(INBOX, SENT);
        stored(INBOX, 7L, 300L, 5);
        stored(SENT, 8L, 500L, 2);
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 20L, 3));
        when(session.allUids(INBOX)).thenReturn(List.of(1L, 3L, 4L));
        when(emailStore.liveUids(7L, 300L)).thenReturn(List.of(1L, 2L, 3L, 5L));
        when(emailStore.markDeleted(7L, 300L, List.of(2L, 5L), NOW)).thenReturn(2);
        when(session.status(SENT)).thenReturn(new MailboxStatus(500L, 5L, 1));
        when(session.allUids(SENT)).thenReturn(List.of(1L));
        when(emailStore.liveUids(8L, 500L)).thenReturn(List.of(1L));

        service.reconcileAccount(ACCOUNT);

        assertThat(metrics.deleted).containsExactly(
                new RecordingSyncMetrics.Deleted(ACCOUNT_ID, 2), new RecordingSyncMetrics.Deleted(ACCOUNT_ID, 0));
        assertThat(metrics.errors).isEmpty();
        assertThat(metrics.synced).as("only the incremental sync times an account").isEmpty();
    }

    @Test
    void aMissingFolderDeletionIsReportedToo() {
        folders(INBOX);
        reconcilesInboxWithNothingGone();
        storedFolders(cursor(INBOX, 7L), cursor(ARCHIVE, 9L));
        when(session.folderNames()).thenReturn(List.of("INBOX"));
        when(syncState.recordFolderMiss(9L)).thenReturn(MailboxReconcileService.MISSES_BEFORE_DELETION);
        when(emailStore.liveUids(9L, 300L)).thenReturn(List.of(4L, 8L));
        when(emailStore.markDeleted(9L, 300L, List.of(4L, 8L), NOW)).thenReturn(2);

        service.reconcileAccount(ACCOUNT);

        assertThat(metrics.deleted).containsExactly(
                new RecordingSyncMetrics.Deleted(ACCOUNT_ID, 0), new RecordingSyncMetrics.Deleted(ACCOUNT_ID, 2));
    }

    @Test
    void aFailedFolderReconciliationCountsItsReasonAndReportsNoDeletion() {
        folders(INBOX);
        stored(INBOX, 7L, 300L, 5);
        when(session.status(INBOX)).thenThrow(new MailServerException("IMAP status failed", SyncFailureReason.TIMEOUT));

        service.reconcileAccount(ACCOUNT);

        assertThat(metrics.errors).containsExactly(
                new RecordingSyncMetrics.Error(ACCOUNT_ID, SyncFailureReason.TIMEOUT));
        assertThat(metrics.deleted).isEmpty();
    }

    @Test
    void aFailedMissingFolderReconciliationIsCountedAsOther() {
        folders(INBOX);
        reconcilesInboxWithNothingGone();
        storedFolders(cursor(ARCHIVE, 9L));
        when(session.folderNames()).thenReturn(List.of("INBOX"));
        when(syncState.recordFolderMiss(9L)).thenThrow(new IllegalStateException("database down"));

        service.reconcileAccount(ACCOUNT);

        assertThat(metrics.errors).containsExactly(
                new RecordingSyncMetrics.Error(ACCOUNT_ID, SyncFailureReason.OTHER));
    }

    @Test
    void aFolderThatCannotBeRegisteredIsCountedAsOther() {
        folders(INBOX);
        when(syncState.loadOrCreate(ACCOUNT_ID, INBOX)).thenThrow(new IllegalStateException("database down"));

        service.reconcileAccount(ACCOUNT);

        assertThat(metrics.errors).containsExactly(
                new RecordingSyncMetrics.Error(ACCOUNT_ID, SyncFailureReason.OTHER));
    }

    @Test
    void anAccountThatCannotBeOpenedCountsItsReason() {
        when(mailServer.open(ACCOUNT)).thenThrow(
                new MailServerException("Cannot connect", SyncFailureReason.CONNECTION));

        assertThatExceptionOfType(MailServerException.class).isThrownBy(() -> service.reconcileAccount(ACCOUNT));

        assertThat(metrics.errors).containsExactly(
                new RecordingSyncMetrics.Error(ACCOUNT_ID, SyncFailureReason.CONNECTION));
    }

    private void reconcilesInboxWithNothingGone() {
        stored(INBOX, 7L, 300L, 5);
        when(session.status(INBOX)).thenReturn(new MailboxStatus(300L, 5L, 1));
        when(session.allUids(INBOX)).thenReturn(List.of(1L));
        when(emailStore.liveUids(7L, 300L)).thenReturn(List.of(1L));
    }

    private void storedFolders(FolderCursor... cursors) {
        when(syncState.storedFolders(ACCOUNT_ID)).thenReturn(List.of(cursors));
    }

    private static FolderCursor cursor(FolderRef folder, long folderId) {
        return new FolderCursor(folderId, ACCOUNT_ID, folder, 300L, 5L);
    }

    private static List<Long> uids(long from, long to) {
        return LongStream.rangeClosed(from, to).boxed().toList();
    }

    private void folders(FolderRef... folders) {
        when(session.resolveFolders(ACCOUNT.folders())).thenReturn(List.of(folders));
    }

    private void stored(FolderRef folder, long folderId, long uidValidity, long lastUid) {
        when(syncState.loadOrCreate(ACCOUNT_ID, folder))
                .thenReturn(new FolderCursor(folderId, ACCOUNT_ID, folder, uidValidity, lastUid));
    }
}
