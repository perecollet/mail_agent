package dev.perecollet.mailagent.sync.application.port.out;

import dev.perecollet.mailagent.sync.domain.FolderCursor;
import dev.perecollet.mailagent.sync.domain.FolderRef;
import dev.perecollet.mailagent.sync.domain.FolderSyncStatus;
import dev.perecollet.mailagent.sync.domain.SyncRunResult;
import java.time.Instant;
import java.util.List;

/** Folder cursors and the history of sync runs. */
public interface SyncStateRepository {

    /**
     * Returns the stored cursor of a folder. Not a pure read: the first time, it inserts the account and folder
     * rows (to obtain the folder id) and returns an uninitialized cursor. For an existing folder it updates the
     * stored role, so a configuration change wins, and clears its missed reconciliations: the server listed it.
     */
    FolderCursor loadOrCreate(String accountId, FolderRef folder);

    /** Cursors of every folder stored for the account, configured or not, ordered by folder id. */
    List<FolderCursor> storedFolders(String accountId);

    /**
     * Counts one more consecutive reconciliation in which the folder was missing from the server (design §5.4).
     *
     * @return the number of consecutive misses, this one included
     * @throws IllegalStateException if the folder does not exist
     */
    int recordFolderMiss(long folderId);

    /** Resets the folder's consecutive misses: the server lists it again. Unknown folders are ignored. */
    void clearFolderMisses(long folderId);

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
     * Records one run of one folder. In the same transaction, a successful {@code INCREMENTAL} run also sets the
     * folder's {@code last_synced_at}, and a successful {@code RECONCILE} run its {@code last_reconciled_at}, to the
     * end of the run. {@code FLAGS} runs and failed runs touch neither.
     *
     * @throws IllegalStateException if the folder does not exist
     */
    void recordRun(SyncRunResult result);

    /**
     * The status of every stored folder, configured or not: its {@code last_synced_at} and, for each kind of run
     * whose latest run failed, that run. Ordered by account id and folder name.
     */
    List<FolderSyncStatus> folderStatuses();

    /**
     * Deletes the runs that started before {@code before}.
     *
     * @return the number of runs deleted
     */
    int deleteRunsBefore(Instant before);
}
