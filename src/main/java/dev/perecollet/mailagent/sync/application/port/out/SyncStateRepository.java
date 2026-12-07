package dev.perecollet.mailagent.sync.application.port.out;

import dev.perecollet.mailagent.sync.domain.FolderCursor;
import dev.perecollet.mailagent.sync.domain.FolderRef;
import dev.perecollet.mailagent.sync.domain.SyncRunResult;

/** Folder cursors and the history of sync runs. */
public interface SyncStateRepository {

    /**
     * Returns the stored cursor of a folder. Not a pure read: the first time, it inserts the account and folder
     * rows (to obtain the folder id) and returns an uninitialized cursor.
     */
    FolderCursor loadOrCreate(String accountId, FolderRef folder);

    /**
     * Stores the cursor of a folder outside a batch: its first initialization, and the jump to
     * {@code UIDNEXT - 1} after a successful pass. Batches move the cursor through {@link EmailStore#storeBatch}
     * and UIDVALIDITY changes through {@link EmailStore#resetFolder}.
     */
    void save(FolderCursor cursor);

    /** Records one run of one folder. */
    void recordRun(SyncRunResult result);
}
