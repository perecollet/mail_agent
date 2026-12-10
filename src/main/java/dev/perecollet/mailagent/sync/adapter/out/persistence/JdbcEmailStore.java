package dev.perecollet.mailagent.sync.adapter.out.persistence;

import dev.perecollet.mailagent.sync.application.port.out.EmailStore;
import dev.perecollet.mailagent.sync.domain.EmailRecord;
import dev.perecollet.mailagent.sync.domain.FetchedAttachment;
import dev.perecollet.mailagent.sync.domain.FlagState;
import dev.perecollet.mailagent.sync.domain.FolderCursor;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stores normalized emails in {@code email} and {@code email_attachment}, and moves the folder cursor in
 * {@code mail_folder}, with explicit Postgres SQL (design D3, D4).
 *
 * <p>Idempotent: an email already stored under the same {@code (folder_id, uid_validity, uid)} is skipped with
 * {@code ON CONFLICT DO NOTHING}, and its attachments are only inserted together with a new email row. If that
 * stored row is marked as deleted it is revived, since the server just returned it again (design §5.2).
 * {@code search_vector} is a generated column and is never written here. The folder row must already exist; it
 * is created by the sync state repository.
 */
@Repository
public class JdbcEmailStore implements EmailStore {

    private static final String INSERT_EMAIL = """
            INSERT INTO email (
                account_id, folder_id, uid_validity, uid,
                message_id, in_reply_to, references_ids,
                direction, from_address, from_name, to_addresses, cc_addresses,
                subject, subject_normalized, sent_at, received_at,
                is_seen, is_provider_important, has_list_unsubscribe, has_attachments,
                body_text, body_stripped, body_truncated, attachment_text, flags_synced_at)
            VALUES (
                :accountId, :folderId, :uidValidity, :uid,
                :messageId, :inReplyTo, :referencesIds,
                :direction, :fromAddress, :fromName, :toAddresses, :ccAddresses,
                :subject, :subjectNormalized, :sentAt, :receivedAt,
                :seen, :providerImportant, :hasListUnsubscribe, :hasAttachments,
                :bodyText, :bodyStripped, :bodyTruncated, :attachmentText, now())
            ON CONFLICT (folder_id, uid_validity, uid) DO NOTHING
            RETURNING id
            """;

    /**
     * Clears {@code deleted_at} on an already stored email that the server returned again: after a UIDVALIDITY
     * that goes A → B → A, the A emails were marked as deleted by the first reset but are back on the server.
     */
    private static final String REVIVE_EMAIL = """
            UPDATE email
               SET deleted_at = NULL
             WHERE folder_id = :folderId
               AND uid_validity = :uidValidity
               AND uid = :uid
               AND deleted_at IS NOT NULL
            """;

    private static final String INSERT_ATTACHMENT = """
            INSERT INTO email_attachment (
                email_id, part_path, file_name, content_type, size_bytes, is_inline, extraction_status)
            VALUES (:emailId, :partPath, :fileName, :contentType, :sizeBytes, :inline, :extractionStatus)
            """;

    /**
     * Initializes the cursor or moves it forward under the same UIDVALIDITY: the stored {@code last_uid} is kept
     * when it is already higher (a retried or out-of-order batch never rewinds it). A different stored UIDVALIDITY
     * matches no row: that change must go through {@link #resetFolder}.
     */
    private static final String ADVANCE_CURSOR = """
            UPDATE mail_folder
               SET last_uid = GREATEST(last_uid, :lastUid),
                   uid_validity = :uidValidity
             WHERE id = :folderId
               AND (uid_validity IS NULL OR uid_validity = :uidValidity)
            """;

    private static final String MARK_OTHER_UID_VALIDITY_DELETED = """
            UPDATE email
               SET deleted_at = now()
             WHERE folder_id = :folderId
               AND uid_validity <> :uidValidity
               AND deleted_at IS NULL
            """;

    private static final String RESET_CURSOR = """
            UPDATE mail_folder
               SET uid_validity = :uidValidity,
                   last_uid = 0
             WHERE id = :folderId
            """;

    private static final String RECENT_UIDS = """
            SELECT uid
              FROM email
             WHERE folder_id = :folderId
               AND uid_validity = :uidValidity
               AND deleted_at IS NULL
               AND received_at >= :since
             ORDER BY uid
            """;

    /**
     * One bulk update from the arrays of UIDs and flags. Joining {@code email} again as {@code prev} exposes the
     * values before the update (Postgres 17 has no {@code OLD} in {@code RETURNING}), so the statement reports
     * which rows actually changed their read status.
     */
    private static final String UPDATE_FLAGS = """
            UPDATE email e
               SET is_seen = f.seen,
                   flags_synced_at = :syncedAt
              FROM unnest(CAST(:uids AS bigint[]), CAST(:seen AS boolean[])) AS f(uid, seen)
              JOIN email prev
                ON prev.folder_id = :folderId
               AND prev.uid_validity = :uidValidity
               AND prev.uid = f.uid
             WHERE e.id = prev.id
               AND e.deleted_at IS NULL
            RETURNING prev.is_seen <> f.seen
            """;

    private static final String LIVE_UIDS = """
            SELECT uid
              FROM email
             WHERE folder_id = :folderId
               AND uid_validity = :uidValidity
               AND deleted_at IS NULL
             ORDER BY uid
            """;

    private static final String MARK_DELETED = """
            UPDATE email
               SET deleted_at = :at
             WHERE folder_id = :folderId
               AND uid_validity = :uidValidity
               AND uid = ANY(CAST(:uids AS bigint[]))
               AND deleted_at IS NULL
            """;

    /** UIDs per {@code markDeleted} statement, so a huge list never becomes one enormous array parameter. */
    static final int MARK_DELETED_CHUNK = 1000;

    private final JdbcClient jdbcClient;

    public JdbcEmailStore(JdbcClient jdbcClient) {
        this.jdbcClient = Objects.requireNonNull(jdbcClient, "jdbcClient");
    }

    /**
     * {@inheritDoc}
     *
     * <p>The cursor's UIDVALIDITY must be the folder's stored one (or the folder must have none yet): a different
     * one is refused with {@link IllegalStateException} and nothing is written, because UIDVALIDITY changes must go
     * through {@link #resetFolder}, which marks the old emails as deleted.
     */
    @Override
    @Transactional
    public void storeBatch(List<EmailRecord> emails, FolderCursor advancedCursor) {
        Objects.requireNonNull(emails, "emails");
        long uidValidity = requireInitialized(advancedCursor);
        for (EmailRecord email : emails) {
            if (email.folderId() != advancedCursor.folderId() || email.uidValidity() != uidValidity) {
                throw new IllegalArgumentException("Email %s does not belong to cursor of folder %d under UIDVALIDITY %d"
                        .formatted(email, advancedCursor.folderId(), uidValidity));
            }
        }
        // Cursor first: a missing folder fails fast with a clear error instead of a foreign-key violation.
        // Same transaction, so the order does not change what is committed.
        int updated = jdbcClient.sql(ADVANCE_CURSOR)
                .param("folderId", advancedCursor.folderId())
                .param("uidValidity", uidValidity)
                .param("lastUid", advancedCursor.lastUid())
                .update();
        if (updated != 1) {
            throw new IllegalStateException(("Folder %d does not exist or is stored under another UIDVALIDITY than %d;"
                    + " UIDVALIDITY changes must go through resetFolder")
                    .formatted(advancedCursor.folderId(), uidValidity));
        }
        for (EmailRecord email : emails) {
            insertEmail(email).ifPresentOrElse(
                    emailId -> insertAttachments(emailId, email.attachments()), () -> reviveIfDeleted(email));
        }
    }

    @Override
    @Transactional
    public int resetFolder(FolderCursor resetCursor) {
        long uidValidity = requireInitialized(resetCursor);
        if (resetCursor.lastUid() != 0L) {
            throw new IllegalArgumentException("A reset cursor must have lastUid 0: " + resetCursor.lastUid());
        }
        int marked = jdbcClient.sql(MARK_OTHER_UID_VALIDITY_DELETED)
                .param("folderId", resetCursor.folderId())
                .param("uidValidity", uidValidity)
                .update();
        int updated = jdbcClient.sql(RESET_CURSOR)
                .param("folderId", resetCursor.folderId())
                .param("uidValidity", uidValidity)
                .update();
        requireFolderRow(updated, resetCursor.folderId());
        return marked;
    }

    @Override
    public List<Long> recentUids(long folderId, long uidValidity, Instant since) {
        Objects.requireNonNull(since, "since");
        return jdbcClient.sql(RECENT_UIDS)
                .param("folderId", folderId)
                .param("uidValidity", uidValidity)
                .param("since", toTimestamp(since))
                .query(Long.class)
                .list();
    }

    @Override
    @Transactional
    public int updateFlags(long folderId, long uidValidity, List<FlagState> flags, Instant syncedAt) {
        Objects.requireNonNull(flags, "flags");
        Objects.requireNonNull(syncedAt, "syncedAt");
        // One entry per UID (the last wins), so no row is matched twice by the join.
        Map<Long, Boolean> seenByUid = new LinkedHashMap<>();
        flags.forEach(flag -> seenByUid.put(flag.uid(), flag.seen()));
        if (seenByUid.isEmpty()) {
            return 0;
        }
        List<Boolean> changed = jdbcClient.sql(UPDATE_FLAGS)
                .param("folderId", folderId)
                .param("uidValidity", uidValidity)
                .param("uids", seenByUid.keySet().toArray(Long[]::new))
                .param("seen", seenByUid.values().toArray(Boolean[]::new))
                .param("syncedAt", toTimestamp(syncedAt))
                .query(Boolean.class)
                .list();
        return (int) changed.stream().filter(Boolean.TRUE::equals).count();
    }

    @Override
    public List<Long> liveUids(long folderId, long uidValidity) {
        return jdbcClient.sql(LIVE_UIDS)
                .param("folderId", folderId)
                .param("uidValidity", uidValidity)
                .query(Long.class)
                .list();
    }

    /** Not one transaction on purpose: each chunk is idempotent, so a retry completes a partial run. */
    @Override
    public int markDeleted(long folderId, long uidValidity, Collection<Long> uids, Instant at) {
        Objects.requireNonNull(uids, "uids");
        Objects.requireNonNull(at, "at");
        List<Long> all = uids.stream().distinct().toList();
        int marked = 0;
        for (int from = 0; from < all.size(); from += MARK_DELETED_CHUNK) {
            List<Long> chunk = all.subList(from, Math.min(from + MARK_DELETED_CHUNK, all.size()));
            marked += jdbcClient.sql(MARK_DELETED)
                    .param("folderId", folderId)
                    .param("uidValidity", uidValidity)
                    .param("uids", chunk.toArray(Long[]::new))
                    .param("at", toTimestamp(at))
                    .update();
        }
        return marked;
    }

    /** Returns the id of the new row, or empty when the email was already stored. */
    private Optional<Long> insertEmail(EmailRecord email) {
        return jdbcClient.sql(INSERT_EMAIL)
                .param("accountId", email.accountId())
                .param("folderId", email.folderId())
                .param("uidValidity", email.uidValidity())
                .param("uid", email.uid())
                .param("messageId", email.messageId())
                .param("inReplyTo", email.inReplyTo())
                .param("referencesIds", toTextArray(email.referencesIds()))
                .param("direction", email.direction().name())
                .param("fromAddress", email.fromAddress())
                .param("fromName", email.fromName())
                .param("toAddresses", toTextArray(email.toAddresses()))
                .param("ccAddresses", toTextArray(email.ccAddresses()))
                .param("subject", email.subject())
                .param("subjectNormalized", email.subjectNormalized())
                .param("sentAt", toTimestamp(email.sentAt()))
                .param("receivedAt", toTimestamp(email.receivedAt()))
                .param("seen", email.seen())
                .param("providerImportant", email.providerImportant())
                .param("hasListUnsubscribe", email.hasListUnsubscribe())
                .param("hasAttachments", email.hasAttachments())
                .param("bodyText", email.bodyText())
                .param("bodyStripped", email.bodyStripped())
                .param("bodyTruncated", email.bodyTruncated())
                .param("attachmentText", email.attachmentText())
                .query(Long.class)
                .optional();
    }

    /** The stored row's content is kept: same UIDVALIDITY and UID means the same message (RFC 3501). */
    private void reviveIfDeleted(EmailRecord email) {
        jdbcClient.sql(REVIVE_EMAIL)
                .param("folderId", email.folderId())
                .param("uidValidity", email.uidValidity())
                .param("uid", email.uid())
                .update();
    }

    private void insertAttachments(long emailId, List<FetchedAttachment> attachments) {
        for (FetchedAttachment attachment : attachments) {
            jdbcClient.sql(INSERT_ATTACHMENT)
                    .param("emailId", emailId)
                    .param("partPath", attachment.partPath())
                    .param("fileName", attachment.fileName())
                    .param("contentType", attachment.contentType())
                    .param("sizeBytes", attachment.sizeBytes())
                    .param("inline", attachment.inline())
                    .param("extractionStatus", attachment.extractionStatus().name())
                    .update();
        }
    }

    private static long requireInitialized(FolderCursor cursor) {
        Objects.requireNonNull(cursor, "cursor");
        if (!cursor.isInitialized()) {
            throw new IllegalArgumentException("Cursor of folder %d has no UIDVALIDITY".formatted(cursor.folderId()));
        }
        return cursor.uidValidity();
    }

    private static void requireFolderRow(int updatedRows, long folderId) {
        if (updatedRows != 1) {
            throw new IllegalStateException("Folder %d does not exist in mail_folder".formatted(folderId));
        }
    }

    /** PgJDBC binds {@code String[]} as a Postgres array, which the {@code text[]} columns accept. */
    private static String[] toTextArray(List<String> values) {
        return values.toArray(String[]::new);
    }

    /** PgJDBC binds {@link OffsetDateTime} to {@code timestamptz}; it has no mapping for {@link Instant}. */
    private static OffsetDateTime toTimestamp(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }
}
