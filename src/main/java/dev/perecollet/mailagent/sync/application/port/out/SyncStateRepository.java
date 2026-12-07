package dev.perecollet.mailagent.sync.application.port.out;

import dev.perecollet.mailagent.sync.domain.FolderCursor;
import dev.perecollet.mailagent.sync.domain.FolderRef;
import dev.perecollet.mailagent.sync.domain.SyncRunResult;

/** Folder cursors and the history of sync runs. */
public interface SyncStateRepository {

    /**
     * Returns the stored cursor of a folder. Not a pure read: the first time, it inserts the account and folder
     * rows (to obtain the folder id) and returns an uninitialized cursor. For an existing folder it updates the
     * stored role, so a configuration change wins.
     */
    FolderCursor loadOrCreate(String accountId, FolderRef folder);

    /**
     * Stores the cursor of a folder outside a batch: its first initialization, and the jump to
     * {@code UIDNEXT - 1} after a successful pass. Batches move the cursor through {@link EmailStore#storeBatch}
     * and UIDVALIDITY changes through {@link EmailStore#resetFolder}. Under the same UIDVALIDITY the stored
     * last UID never moves backwards.
     *
     * @throws IllegalArgumentException if the cursor is not initialized
     * @throws IllegalStateException    if the folder does not exist or is stored under a different UIDVALIDITY
     */
    void save(FolderCursor cursor);

    /**
     * Records one run of one folder. After a successful {@code INCREMENTAL} run it also sets the folder's
     * {@code last_synced_at} to the end of the run, in the same transaction.
     *
     * @throws IllegalStateException if the folder does not exist
     */
    void recordRun(SyncRunResult result);
}
