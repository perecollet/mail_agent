package dev.perecollet.mailagent.sync.adapter.out.persistence;

import dev.perecollet.mailagent.sync.application.port.out.SyncStateRepository;
import dev.perecollet.mailagent.sync.domain.FolderCursor;
import dev.perecollet.mailagent.sync.domain.FolderRef;
import dev.perecollet.mailagent.sync.domain.FolderRole;
import dev.perecollet.mailagent.sync.domain.FolderSyncStatus;
import dev.perecollet.mailagent.sync.domain.SyncKind;
import dev.perecollet.mailagent.sync.domain.SyncRunResult;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Folder cursors in {@code mail_folder} and the run history in {@code sync_run}, with explicit Postgres SQL
 * (design D3). Owns {@code mail_folder.last_synced_at}: the end of the last successful incremental pass, written
 * together with its {@code sync_run} row.
 */
@Repository
public class JdbcSyncStateRepository implements SyncStateRepository {

    private static final String INSERT_ACCOUNT = """
            INSERT INTO mail_account (id) VALUES (:accountId)
            ON CONFLICT (id) DO NOTHING
            """;

    /**
     * Creates the folder the first time and returns its cursor. On conflict the role is updated (a configuration
     * change wins) and the missed reconciliations cleared (the server listed the folder); updating also makes
     * {@code RETURNING} yield the existing row.
     */
    private static final String UPSERT_FOLDER = """
            INSERT INTO mail_folder (account_id, name, role) VALUES (:accountId, :name, :role)
            ON CONFLICT (account_id, name) DO UPDATE SET role = EXCLUDED.role, missed_reconciles = 0
            RETURNING id, uid_validity, last_uid
            """;

    private static final String STORED_FOLDERS = """
            SELECT id, name, role, uid_validity, last_uid
              FROM mail_folder
             WHERE account_id = :accountId
             ORDER BY id
            """;

    private static final String RECORD_MISS = """
            UPDATE mail_folder SET missed_reconciles = missed_reconciles + 1
             WHERE id = :folderId
            RETURNING missed_reconciles
            """;

    private static final String CLEAR_MISSES = """
            UPDATE mail_folder SET missed_reconciles = 0 WHERE id = :folderId AND missed_reconciles <> 0
            """;

    /**
     * Initializes the cursor or moves it forward under the same UIDVALIDITY; {@code last_uid} never goes back.
     * A different stored UIDVALIDITY matches no row: that change must go through {@code EmailStore.resetFolder}.
     */
    private static final String SAVE_CURSOR = """
            UPDATE mail_folder
               SET uid_validity = :uidValidity,
                   last_uid = GREATEST(last_uid, :lastUid)
             WHERE id = :folderId
               AND (uid_validity IS NULL OR uid_validity = :uidValidity)
            """;

    /** Inserts nothing when the folder does not exist, so a missing folder is detected by the row count. */
    private static final String INSERT_RUN = """
            INSERT INTO sync_run (
                folder_id, kind, status, started_at, finished_at, messages_fetched, messages_updated, error_message)
            SELECT id, :kind, :status, :startedAt, :finishedAt, :messagesFetched, :messagesUpdated, :errorMessage
              FROM mail_folder
             WHERE id = :folderId
            """;

    private static final String MARK_SYNCED = """
            UPDATE mail_folder SET last_synced_at = :finishedAt WHERE id = :folderId
            """;

    private static final String MARK_RECONCILED = """
            UPDATE mail_folder SET last_reconciled_at = :finishedAt WHERE id = :folderId
            """;

    /**
     * Each folder with the latest run of each kind, kept only when it failed: a later success of another kind does
     * not hide a failure. A folder without such failures yields one row with null run columns.
     * {@code ix_sync_run_folder_started} serves the lateral subquery.
     */
    private static final String FOLDER_STATUSES = """
            SELECT f.id, f.account_id, f.name, f.last_synced_at, r.kind, r.finished_at, r.error_message
              FROM mail_folder f
              LEFT JOIN LATERAL (
                    SELECT latest.kind, latest.finished_at, latest.error_message
                      FROM (SELECT DISTINCT ON (kind) kind, status, finished_at, error_message
                              FROM sync_run
                             WHERE folder_id = f.id
                               AND status <> 'RUNNING'
                             ORDER BY kind, started_at DESC, id DESC) latest
                     WHERE latest.status = 'FAILED') r ON true
             ORDER BY f.account_id, f.name, f.id, r.kind
            """;

    private static final String DELETE_RUNS_BEFORE = """
            DELETE FROM sync_run WHERE started_at < :before
            """;

    private final JdbcClient jdbcClient;

    public JdbcSyncStateRepository(JdbcClient jdbcClient) {
        this.jdbcClient = Objects.requireNonNull(jdbcClient, "jdbcClient");
    }

    @Override
    @Transactional
    public FolderCursor loadOrCreate(String accountId, FolderRef folder) {
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(folder, "folder");
        jdbcClient.sql(INSERT_ACCOUNT).param("accountId", accountId).update();
        return jdbcClient.sql(UPSERT_FOLDER)
                .param("accountId", accountId)
                .param("name", folder.name())
                .param("role", folder.role().name())
                .query((rs, rowNum) -> new FolderCursor(
                        rs.getLong("id"),
                        accountId,
                        folder,
                        rs.getObject("uid_validity", Long.class),
                        rs.getLong("last_uid")))
                .single();
    }

    @Override
    public List<FolderCursor> storedFolders(String accountId) {
        Objects.requireNonNull(accountId, "accountId");
        return jdbcClient.sql(STORED_FOLDERS)
                .param("accountId", accountId)
                .query((rs, rowNum) -> new FolderCursor(
                        rs.getLong("id"),
                        accountId,
                        new FolderRef(rs.getString("name"), FolderRole.valueOf(rs.getString("role"))),
                        rs.getObject("uid_validity", Long.class),
                        rs.getLong("last_uid")))
                .list();
    }

    @Override
    @Transactional
    public int recordFolderMiss(long folderId) {
        return jdbcClient.sql(RECORD_MISS)
                .param("folderId", folderId)
                .query(Integer.class)
                .optional()
                .orElseThrow(() -> new IllegalStateException(
                        "Folder %d does not exist in mail_folder".formatted(folderId)));
    }

    @Override
    @Transactional
    public void clearFolderMisses(long folderId) {
        jdbcClient.sql(CLEAR_MISSES).param("folderId", folderId).update();
    }

    @Override
    @Transactional
    public void save(FolderCursor cursor) {
        Objects.requireNonNull(cursor, "cursor");
        if (!cursor.isInitialized()) {
            throw new IllegalArgumentException("Cursor of folder %d has no UIDVALIDITY".formatted(cursor.folderId()));
        }
        int updated = jdbcClient.sql(SAVE_CURSOR)
                .param("folderId", cursor.folderId())
                .param("uidValidity", cursor.uidValidity())
                .param("lastUid", cursor.lastUid())
                .update();
        if (updated != 1) {
            throw new IllegalStateException(("Folder %d does not exist or is stored under another UIDVALIDITY than %d;"
                    + " UIDVALIDITY changes must go through EmailStore.resetFolder")
                    .formatted(cursor.folderId(), cursor.uidValidity()));
        }
    }

    /**
     * Inserts the {@code sync_run} row and, for a successful incremental pass, sets the folder's
     * {@code last_synced_at} to the end of the run, in one transaction. A missing folder fails with
     * {@link IllegalStateException}.
     */
    @Override
    @Transactional
    public void recordRun(SyncRunResult result) {
        Objects.requireNonNull(result, "result");
        int inserted = jdbcClient.sql(INSERT_RUN)
                .param("folderId", result.folderId())
                .param("kind", result.kind().name())
                .param("status", result.succeeded() ? "SUCCESS" : "FAILED")
                .param("startedAt", toTimestamp(result.startedAt()))
                .param("finishedAt", toTimestamp(result.finishedAt()))
                .param("messagesFetched", result.messagesFetched())
                .param("messagesUpdated", result.messagesUpdated())
                .param("errorMessage", result.errorMessage())
                .update();
        if (inserted != 1) {
            throw new IllegalStateException("Folder %d does not exist in mail_folder".formatted(result.folderId()));
        }
        if (result.succeeded() && result.kind() == SyncKind.INCREMENTAL) {
            jdbcClient.sql(MARK_SYNCED)
                    .param("folderId", result.folderId())
                    .param("finishedAt", toTimestamp(result.finishedAt()))
                    .update();
        }
        if (result.succeeded() && result.kind() == SyncKind.RECONCILE) {
            jdbcClient.sql(MARK_RECONCILED)
                    .param("folderId", result.folderId())
                    .param("finishedAt", toTimestamp(result.finishedAt()))
                    .update();
        }
    }

    @Override
    public List<FolderSyncStatus> folderStatuses() {
        Map<Long, FolderRow> folders = new LinkedHashMap<>();
        jdbcClient.sql(FOLDER_STATUSES).query(rs -> {
            String accountId = rs.getString("account_id");
            String name = rs.getString("name");
            Instant lastSyncedAt = toInstant(rs.getObject("last_synced_at", OffsetDateTime.class));
            FolderRow folder = folders.computeIfAbsent(rs.getLong("id"),
                    id -> new FolderRow(accountId, name, lastSyncedAt, new ArrayList<>()));
            String kind = rs.getString("kind");
            if (kind != null) {
                folder.failures().add(new FolderSyncStatus.FailedRun(SyncKind.valueOf(kind),
                        toInstant(rs.getObject("finished_at", OffsetDateTime.class)), rs.getString("error_message")));
            }
        });
        return folders.values().stream()
                .map(f -> new FolderSyncStatus(f.accountId(), f.name(), f.lastSyncedAt(), f.failures()))
                .toList();
    }

    @Override
    @Transactional
    public int deleteRunsBefore(Instant before) {
        Objects.requireNonNull(before, "before");
        return jdbcClient.sql(DELETE_RUNS_BEFORE).param("before", toTimestamp(before)).update();
    }

    private static Instant toInstant(OffsetDateTime timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private record FolderRow(
            String accountId, String name, Instant lastSyncedAt, List<FolderSyncStatus.FailedRun> failures) {}

    /** PgJDBC binds {@link OffsetDateTime} to {@code timestamptz}; it has no mapping for {@link Instant}. */
    private static OffsetDateTime toTimestamp(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
