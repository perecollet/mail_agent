package dev.perecollet.mailagent.sync.application.port.out;

import dev.perecollet.mailagent.sync.domain.EmailRecord;
import dev.perecollet.mailagent.sync.domain.FolderCursor;
import java.util.List;

/** Writes normalized emails to the index. */
public interface EmailStore {

    /**
     * Stores a batch of emails and the folder cursor advanced past them, in one transaction. Idempotent: an
     * email already stored under the same {@code (folder_id, uid_validity, uid)} is left unchanged. This is the
     * only way the cursor moves while messages are being fetched.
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
}
