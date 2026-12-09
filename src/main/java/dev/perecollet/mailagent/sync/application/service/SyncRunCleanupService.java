package dev.perecollet.mailagent.sync.application.service;

import dev.perecollet.mailagent.sync.application.port.in.CleanupSyncRuns;
import dev.perecollet.mailagent.sync.application.port.out.SyncStateRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Deletes {@code sync_run} rows that started before now minus {@code run-retention} (design §5.1). */
public class SyncRunCleanupService implements CleanupSyncRuns {

    private static final Logger log = LoggerFactory.getLogger(SyncRunCleanupService.class);

    private final SyncStateRepository syncState;
    private final SyncSettings settings;
    private final Clock clock;

    public SyncRunCleanupService(SyncStateRepository syncState, SyncSettings settings, Clock clock) {
        this.syncState = Objects.requireNonNull(syncState, "syncState");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public int cleanup() {
        Instant before = clock.instant().minus(settings.runRetention());
        int deleted = syncState.deleteRunsBefore(before);
        log.info("Deleted {} sync runs started before {}", deleted, before);
        return deleted;
    }
}
