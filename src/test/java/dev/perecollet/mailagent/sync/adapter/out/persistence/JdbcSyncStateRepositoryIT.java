package dev.perecollet.mailagent.sync.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.perecollet.mailagent.TestcontainersConfiguration;
import dev.perecollet.mailagent.sync.application.port.out.EmailStore;
import dev.perecollet.mailagent.sync.application.port.out.SyncStateRepository;
import dev.perecollet.mailagent.sync.domain.Direction;
import dev.perecollet.mailagent.sync.domain.EmailRecord;
import dev.perecollet.mailagent.sync.domain.FolderCursor;
import dev.perecollet.mailagent.sync.domain.FolderRef;
import dev.perecollet.mailagent.sync.domain.FolderRole;
import dev.perecollet.mailagent.sync.domain.FolderSyncStatus;
import dev.perecollet.mailagent.sync.domain.FolderSyncStatus.FailedRun;
import dev.perecollet.mailagent.sync.domain.SyncKind;
import dev.perecollet.mailagent.sync.domain.SyncRunResult;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Not wrapped in a test transaction, so that the repository's own commits are what is observed. */
@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({JdbcSyncStateRepository.class, JdbcEmailStore.class, TestcontainersConfiguration.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class JdbcSyncStateRepositoryIT {

    private static final String ACCOUNT = "test";
    private static final FolderRef INBOX = new FolderRef("INBOX", FolderRole.INBOX);
    private static final FolderRef SENT = new FolderRef("Sent", FolderRole.SENT);
    private static final Instant STARTED_AT = Instant.parse("2026-03-01T09:00:00Z");
    private static final Instant FINISHED_AT = Instant.parse("2026-03-01T09:00:42Z");

    @Autowired
    private SyncStateRepository repository;

    @Autowired
    private EmailStore emailStore;

    @Autowired
    private JdbcClient jdbc;

    @BeforeEach
    void cleanTables() {
        jdbc.sql("TRUNCATE email_attachment, email, sync_run, mail_folder, mail_account CASCADE").update();
    }

    @Test
    void loadOrCreateCreatesAccountAndFolderWithAnUninitializedCursor() {
        FolderCursor cursor = repository.loadOrCreate(ACCOUNT, SENT);

        assertThat(cursor.folderId()).isPositive();
        assertThat(cursor).isEqualTo(FolderCursor.uninitialized(cursor.folderId(), ACCOUNT, SENT));
        assertThat(jdbc.sql("SELECT id FROM mail_account").query(String.class).list()).containsExactly(ACCOUNT);
        assertThat(folderRows()).containsExactly(cursor.folderId() + "|test|Sent|SENT");
        assertThat(lastSyncedAt(cursor.folderId())).isNull();
    }

    @Test
    void repeatedLoadOrCreateReturnsTheSameFolderWithoutDuplicates() {
        FolderCursor first = repository.loadOrCreate(ACCOUNT, INBOX);

        FolderCursor second = repository.loadOrCreate(ACCOUNT, INBOX);

        assertThat(second).isEqualTo(first);
        assertThat(count("mail_account")).isOne();
        assertThat(count("mail_folder")).isOne();
    }

    @Test
    void loadOrCreateUpdatesAChangedRoleAndKeepsTheCursor() {
        FolderCursor created = repository.loadOrCreate(ACCOUNT, new FolderRef("Archive", FolderRole.OTHER));
        repository.save(created.resetTo(100).advancedTo(5));
        FolderRef asSent = new FolderRef("Archive", FolderRole.SENT);

        FolderCursor reloaded = repository.loadOrCreate(ACCOUNT, asSent);

        assertThat(reloaded).isEqualTo(new FolderCursor(created.folderId(), ACCOUNT, asSent, 100L, 5));
        assertThat(folderRows()).containsExactly(created.folderId() + "|test|Archive|SENT");
    }

    @Test
    void foldersAreDistinguishedByAccountAndName() {
        long inbox = repository.loadOrCreate(ACCOUNT, INBOX).folderId();
        long sent = repository.loadOrCreate(ACCOUNT, SENT).folderId();
        long otherAccount = repository.loadOrCreate("other", INBOX).folderId();

        assertThat(List.of(inbox, sent, otherAccount)).doesNotHaveDuplicates();
        assertThat(count("mail_account")).isEqualTo(2);
        assertThat(count("mail_folder")).isEqualTo(3);
    }

    @Test
    void savedCursorRoundTripsAndOnlyAffectsItsFolder() {
        FolderCursor inbox = repository.loadOrCreate(ACCOUNT, INBOX);
        FolderCursor sent = repository.loadOrCreate(ACCOUNT, SENT);
        FolderCursor advanced = inbox.resetTo(100).advancedTo(42);

        repository.save(advanced);

        assertThat(repository.loadOrCreate(ACCOUNT, INBOX)).isEqualTo(advanced);
        assertThat(repository.loadOrCreate(ACCOUNT, SENT)).isEqualTo(sent);
        assertThat(lastSyncedAt(inbox.folderId())).isNull();
    }

    @Test
    void saveNeverMovesBackwardsUnderTheSameUidValidity() {
        FolderCursor base = repository.loadOrCreate(ACCOUNT, INBOX).resetTo(100);
        repository.save(base.advancedTo(10));

        repository.save(base.advancedTo(4));

        assertThat(repository.loadOrCreate(ACCOUNT, INBOX).lastUid()).isEqualTo(10);

        repository.save(base.advancedTo(12));
        assertThat(repository.loadOrCreate(ACCOUNT, INBOX).lastUid()).isEqualTo(12);
    }

    @Test
    void saveUnderADifferentUidValidityFailsAndLeavesTheCursorUnchanged() {
        FolderCursor created = repository.loadOrCreate(ACCOUNT, INBOX);
        FolderCursor stored = created.resetTo(100).advancedTo(10);
        repository.save(stored);

        assertThatThrownBy(() -> repository.save(created.resetTo(200).advancedTo(30)))
                .isInstanceOf(IllegalStateException.class);

        assertThat(repository.loadOrCreate(ACCOUNT, INBOX)).isEqualTo(stored);
    }

    @Test
    void saveRejectsAnUninitializedCursor() {
        FolderCursor created = repository.loadOrCreate(ACCOUNT, INBOX);
        FolderCursor stored = created.resetTo(100).advancedTo(10);
        repository.save(stored);

        assertThatThrownBy(() -> repository.save(created)).isInstanceOf(IllegalArgumentException.class);

        assertThat(repository.loadOrCreate(ACCOUNT, INBOX)).isEqualTo(stored);
    }

    @Test
    void saveForAMissingFolderFails() {
        long missing = repository.loadOrCreate(ACCOUNT, INBOX).folderId() + 1000;
        FolderCursor orphan = new FolderCursor(missing, ACCOUNT, INBOX, 100L, 1);

        assertThatThrownBy(() -> repository.save(orphan)).isInstanceOf(IllegalStateException.class);

        assertThat(count("mail_folder")).isOne();
    }

    @ParameterizedTest
    @EnumSource(SyncKind.class)
    void recordRunStoresASuccessfulRun(SyncKind kind) {
        long folderId = repository.loadOrCreate(ACCOUNT, INBOX).folderId();

        repository.recordRun(SyncRunResult.success(folderId, kind, STARTED_AT, FINISHED_AT, 7, 3));

        assertThat(runRows()).containsExactly(new SyncRunResult(folderId, kind, STARTED_AT, FINISHED_AT, 7, 3, null));
        assertThat(runStatuses()).containsExactly("SUCCESS");
    }

    @Test
    void recordRunStoresOneRowPerRunIncludingFailures() {
        long folderId = repository.loadOrCreate(ACCOUNT, INBOX).folderId();
        SyncRunResult success = SyncRunResult.success(folderId, SyncKind.INCREMENTAL, STARTED_AT, FINISHED_AT, 1, 0);
        SyncRunResult failure = SyncRunResult.failure(
                folderId, SyncKind.INCREMENTAL, STARTED_AT, FINISHED_AT, 2, "Connection reset");

        repository.recordRun(success);
        repository.recordRun(failure);

        assertThat(runRows()).containsExactly(success, failure);
        assertThat(runStatuses()).containsExactly("SUCCESS", "FAILED");
    }

    @Test
    void successfulIncrementalRunSetsLastSyncedAtToItsFinishTimeOnItsFolderOnly() {
        long inbox = repository.loadOrCreate(ACCOUNT, INBOX).folderId();
        long sent = repository.loadOrCreate(ACCOUNT, SENT).folderId();

        repository.recordRun(
                SyncRunResult.success(inbox, SyncKind.INCREMENTAL, STARTED_AT, FINISHED_AT, 1, 0));

        assertThat(lastSyncedAt(inbox).toInstant()).isEqualTo(FINISHED_AT);
        assertThat(lastSyncedAt(sent)).isNull();
    }

    @ParameterizedTest
    @EnumSource(SyncKind.class)
    void failedRunLeavesLastSyncedAtUnchanged(SyncKind kind) {
        long folderId = folderSyncedAt(FINISHED_AT);

        repository.recordRun(SyncRunResult.failure(
                folderId, kind, FINISHED_AT.plusSeconds(60), FINISHED_AT.plusSeconds(90), 0, "Connection reset"));

        assertThat(lastSyncedAt(folderId).toInstant()).isEqualTo(FINISHED_AT);
    }

    @ParameterizedTest
    @EnumSource(value = SyncKind.class, names = {"FLAGS", "RECONCILE"})
    void successfulNonIncrementalRunLeavesLastSyncedAtUnchanged(SyncKind kind) {
        long folderId = folderSyncedAt(FINISHED_AT);

        repository.recordRun(SyncRunResult.success(
                folderId, kind, FINISHED_AT.plusSeconds(60), FINISHED_AT.plusSeconds(90), 0, 1));

        assertThat(lastSyncedAt(folderId).toInstant()).isEqualTo(FINISHED_AT);
    }

    @Test
    void folderStatusesShowsEachFolderWithItsLastSyncAndTheLatestFailureOfEachKind() {
        long inbox = repository.loadOrCreate(ACCOUNT, INBOX).folderId();
        long sent = repository.loadOrCreate(ACCOUNT, SENT).folderId();
        repository.loadOrCreate("other", INBOX);
        Instant later = FINISHED_AT.plusSeconds(60);
        Instant latest = FINISHED_AT.plusSeconds(120);
        // INBOX: incremental fine, flags failed twice (only the latest is shown), reconcile failed then recovered
        repository.recordRun(SyncRunResult.success(inbox, SyncKind.INCREMENTAL, STARTED_AT, FINISHED_AT, 1, 0));
        repository.recordRun(SyncRunResult.failure(inbox, SyncKind.FLAGS, STARTED_AT, FINISHED_AT, 0, "Old"));
        repository.recordRun(SyncRunResult.failure(inbox, SyncKind.FLAGS, later, later, 0, "Timeout"));
        repository.recordRun(SyncRunResult.failure(inbox, SyncKind.RECONCILE, STARTED_AT, FINISHED_AT, 0, "Gone"));
        repository.recordRun(SyncRunResult.success(inbox, SyncKind.RECONCILE, later, later, 0, 0));
        // Sent: a later successful flags run does not hide the failed incremental one
        repository.recordRun(SyncRunResult.failure(sent, SyncKind.INCREMENTAL, later, later, 0, "Connection reset"));
        repository.recordRun(SyncRunResult.success(sent, SyncKind.FLAGS, latest, latest, 0, 0));

        assertThat(repository.folderStatuses()).containsExactly(
                new FolderSyncStatus("other", "INBOX", null, List.of()),
                new FolderSyncStatus(ACCOUNT, "INBOX", FINISHED_AT,
                        List.of(new FailedRun(SyncKind.FLAGS, later, "Timeout"))),
                new FolderSyncStatus(ACCOUNT, "Sent", null,
                        List.of(new FailedRun(SyncKind.INCREMENTAL, later, "Connection reset"))));
    }

    @Test
    void folderStatusesIsEmptyBeforeTheFirstSync() {
        assertThat(repository.folderStatuses()).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(SyncKind.class)
    void recordRunForAMissingFolderFailsWithoutWritingARow(SyncKind kind) {
        long missing = repository.loadOrCreate(ACCOUNT, INBOX).folderId() + 1000;

        assertThatThrownBy(() -> repository.recordRun(
                        SyncRunResult.success(missing, kind, STARTED_AT, FINISHED_AT, 0, 0)))
                .isInstanceOf(IllegalStateException.class);

        assertThat(count("sync_run")).isZero();
    }

    @Test
    void cursorAdvancedByTheEmailStoreIsReturnedByLoadOrCreate() {
        FolderCursor created = repository.loadOrCreate(ACCOUNT, INBOX);
        FolderCursor advanced = created.resetTo(100).advancedTo(1);
        EmailRecord email = new EmailRecord(
                ACCOUNT, created.folderId(), 100, 1, "msg-1@example.com", null, List.of(), Direction.INBOUND,
                "sender@example.org", "Example Sender", List.of("me@example.com"), List.of(), "Invented subject",
                "invented subject", STARTED_AT, STARTED_AT, false, false, false, "Invented body", "Invented body",
                false, null, List.of());

        emailStore.storeBatch(List.of(email), advanced);

        assertThat(repository.loadOrCreate(ACCOUNT, INBOX)).isEqualTo(advanced);
        assertThat(count("email")).isOne();
    }

    @Test
    void deleteRunsBeforeRemovesOnlyOlderRunsAndReturnsTheCount() {
        long folderId = repository.loadOrCreate(ACCOUNT, INBOX).folderId();
        Instant cutoff = Instant.parse("2026-02-01T00:00:00Z");
        for (Instant at : List.of(cutoff.minusSeconds(86_400), cutoff.minusSeconds(1), cutoff, cutoff.plusSeconds(1))) {
            repository.recordRun(SyncRunResult.success(folderId, SyncKind.FLAGS, at, at, 1, 0));
        }

        int deleted = repository.deleteRunsBefore(cutoff);

        assertThat(deleted).isEqualTo(2);
        assertThat(runRows()).extracting(SyncRunResult::startedAt).containsExactly(cutoff, cutoff.plusSeconds(1));
        assertThat(repository.deleteRunsBefore(cutoff)).isZero();
        assertThat(count("mail_folder")).isOne();
    }

    @Test
    void aSuccessfulReconcileRunSetsLastReconciledAtToItsFinishTime() {
        long folderId = repository.loadOrCreate(ACCOUNT, INBOX).folderId();
        long other = repository.loadOrCreate(ACCOUNT, SENT).folderId();

        repository.recordRun(SyncRunResult.success(folderId, SyncKind.RECONCILE, STARTED_AT, FINISHED_AT, 5, 1));

        assertThat(lastReconciledAt(folderId).toInstant()).isEqualTo(FINISHED_AT);
        assertThat(lastReconciledAt(other)).isNull();
        assertThat(lastSyncedAt(folderId)).isNull();
    }

    @Test
    void otherRunsLeaveLastReconciledAtUnchanged() {
        long folderId = repository.loadOrCreate(ACCOUNT, INBOX).folderId();
        repository.recordRun(SyncRunResult.success(folderId, SyncKind.RECONCILE, STARTED_AT, FINISHED_AT, 5, 1));
        Instant later = FINISHED_AT.plusSeconds(3600);

        repository.recordRun(SyncRunResult.success(folderId, SyncKind.INCREMENTAL, later, later, 1, 0));
        repository.recordRun(SyncRunResult.success(folderId, SyncKind.FLAGS, later, later, 1, 0));
        repository.recordRun(SyncRunResult.failure(folderId, SyncKind.RECONCILE, later, later, 0, "Empty list"));

        assertThat(lastReconciledAt(folderId).toInstant()).isEqualTo(FINISHED_AT);
    }

    private OffsetDateTime lastReconciledAt(long folderId) {
        return jdbc.sql("SELECT last_reconciled_at FROM mail_folder WHERE id = ?")
                .param(folderId)
                .query((rs, n) -> new Timestamped(rs.getObject(1, OffsetDateTime.class)))
                .single()
                .at();
    }

    private long folderSyncedAt(Instant finishedAt) {
        long folderId = repository.loadOrCreate(ACCOUNT, INBOX).folderId();
        repository.recordRun(
                SyncRunResult.success(folderId, SyncKind.INCREMENTAL, STARTED_AT, finishedAt, 0, 0));
        return folderId;
    }

    @Test
    void storedFoldersReturnsEveryFolderOfTheAccountWithItsCursor() {
        FolderCursor inbox = repository.loadOrCreate(ACCOUNT, INBOX);
        repository.save(inbox.resetTo(300L).advancedTo(12L));
        FolderCursor sent = repository.loadOrCreate(ACCOUNT, SENT);
        repository.loadOrCreate("other", INBOX);

        assertThat(repository.storedFolders(ACCOUNT)).containsExactly(
                new FolderCursor(inbox.folderId(), ACCOUNT, INBOX, 300L, 12L), sent);
        assertThat(repository.storedFolders("unknown")).isEmpty();
    }

    @Test
    void recordFolderMissCountsConsecutiveMissesUntilCleared() {
        long folderId = repository.loadOrCreate(ACCOUNT, INBOX).folderId();

        assertThat(repository.recordFolderMiss(folderId)).isOne();
        assertThat(repository.recordFolderMiss(folderId)).isEqualTo(2);
        repository.clearFolderMisses(folderId);
        assertThat(missedReconciles(folderId)).isZero();
        assertThat(repository.recordFolderMiss(folderId)).isOne();
    }

    @Test
    void loadOrCreateClearsTheMissesOfAFolderTheServerListsAgain() {
        long folderId = repository.loadOrCreate(ACCOUNT, INBOX).folderId();
        repository.recordFolderMiss(folderId);
        repository.recordFolderMiss(folderId);

        repository.loadOrCreate(ACCOUNT, INBOX);

        assertThat(missedReconciles(folderId)).isZero();
    }

    @Test
    void recordFolderMissOnAnUnknownFolderFails() {
        assertThatThrownBy(() -> repository.recordFolderMiss(999_999L)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void clearFolderMissesOnAnUnknownFolderIsIgnored() {
        repository.clearFolderMisses(999_999L);

        assertThat(count("mail_folder")).isZero();
    }

    private int missedReconciles(long folderId) {
        return jdbc.sql("SELECT missed_reconciles FROM mail_folder WHERE id = ?")
                .param(folderId)
                .query(Integer.class)
                .single();
    }

    private List<String> folderRows() {
        return jdbc.sql("SELECT concat_ws('|', id, account_id, name, role) FROM mail_folder ORDER BY id")
                .query(String.class)
                .list();
    }

    private long count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Long.class).single();
    }

    private OffsetDateTime lastSyncedAt(long folderId) {
        return jdbc.sql("SELECT last_synced_at FROM mail_folder WHERE id = ?")
                .param(folderId)
                .query((rs, n) -> new Timestamped(rs.getObject(1, OffsetDateTime.class)))
                .single()
                .at();
    }

    private List<SyncRunResult> runRows() {
        return jdbc.sql("SELECT * FROM sync_run ORDER BY id")
                .query((rs, n) -> new SyncRunResult(
                        rs.getLong("folder_id"),
                        SyncKind.valueOf(rs.getString("kind")),
                        rs.getObject("started_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("finished_at", OffsetDateTime.class).toInstant(),
                        rs.getInt("messages_fetched"),
                        rs.getInt("messages_updated"),
                        rs.getString("error_message")))
                .list();
    }

    private List<String> runStatuses() {
        return jdbc.sql("SELECT status FROM sync_run ORDER BY id").query(String.class).list();
    }

    /** Wraps a nullable column: {@code single()} rejects a null row value. */
    private record Timestamped(OffsetDateTime at) {}
}
