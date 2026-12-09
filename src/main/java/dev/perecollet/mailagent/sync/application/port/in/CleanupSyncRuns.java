package dev.perecollet.mailagent.sync.application.port.in;

/** Deletes the {@code sync_run} history older than the configured retention. */
public interface CleanupSyncRuns {

    /** @return the number of runs deleted */
    int cleanup();
}
