package dev.perecollet.mailagent.sync.application.port.out;

import dev.perecollet.mailagent.sync.domain.EmailRecord;
import dev.perecollet.mailagent.sync.domain.FlagState;
import dev.perecollet.mailagent.sync.domain.FolderCursor;
import java.time.Instant;
import java.util.Collection;
import java.util.List;

/** Writes normalized emails to the index and keeps their flags up to date. */
public interface EmailStore {

    /**
     * Stores a batch of emails and the folder cursor advanced past them, in one transaction. Idempotent: an
     * email already stored under the same {@code (folder_id, uid_validity, uid)} is left unchanged, except that it
     * is no longer marked as deleted (the server returned it again, e.g. after UIDVALIDITY went A → B → A). This is
     * the only way the cursor moves while messages are being fetched.
     *
     * @throws IllegalArgumentException if the cursor is not initialized or an email does not belong to it
     * @throws IllegalStateException    if the folder does not exist or is stored under a different UIDVALIDITY;
     *                                  UIDVALIDITY changes must go through {@link #resetFolder}. Nothing is written
     */
    void storeBatch(List<EmailRecord> emails, FolderCursor advancedCursor);

    /**
     * Handles a UIDVALIDITY change, in one transaction: marks as deleted every stored email of the folder under
     * another UIDVALIDITY, and stores the reset cursor so the folder is imported again from scratch.
     *
     * @param resetCursor the folder's cursor after {@code FolderCursor.resetTo(newUidValidity)}
     * @return the number of emails marked as deleted
     */
    int resetFolder(FolderCursor resetCursor);

    /**
     * UIDs of the folder's stored emails under {@code uidValidity} received at or after {@code since} and not marked
     * as deleted, in ascending order: the emails whose flags are refreshed (design §5.3).
     */
    List<Long> recentUids(long folderId, long uidValidity, Instant since);

    /**
     * Stores the flags read from the server, in one transaction. Only non-deleted emails of the folder under
     * {@code uidValidity} are touched: each gets {@code flags_synced_at = syncedAt}, and its read status changes
     * only where it differs. Unknown UIDs are ignored.
     *
     * @return the number of emails whose read status changed
     */
    int updateFlags(long folderId, long uidValidity, List<FlagState> flags, Instant syncedAt);

    /** UIDs of the folder's stored emails under {@code uidValidity} that are not marked as deleted (design §5.4). */
    List<Long> liveUids(long folderId, long uidValidity);

    /**
     * Sets {@code deleted_at = at} on the given emails of the folder under {@code uidValidity} that are not deleted
     * yet. Idempotent: already deleted rows keep their date and are never revived; unknown UIDs are ignored.
     *
     * @return the number of emails marked
     */
    int markDeleted(long folderId, long uidValidity, Collection<Long> uids, Instant at);
}
