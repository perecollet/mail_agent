package dev.perecollet.mailagent.sync.application.service;

import dev.perecollet.mailagent.sync.application.port.in.GetSyncStatus;
import dev.perecollet.mailagent.sync.application.port.out.SyncStateRepository;
import dev.perecollet.mailagent.sync.domain.FolderSyncStatus;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Reads the sync status of the stored folders from the run history, keeping only the configured accounts: an
 * account removed from the configuration keeps its rows but is no longer reported.
 */
public class SyncStatusService implements GetSyncStatus {

    private final SyncStateRepository syncStateRepository;
    private final Set<String> accountIds;

    public SyncStatusService(SyncStateRepository syncStateRepository, Set<String> accountIds) {
        this.syncStateRepository = Objects.requireNonNull(syncStateRepository, "syncStateRepository");
        this.accountIds = Set.copyOf(accountIds);
    }

    @Override
    public List<FolderSyncStatus> folders() {
        return syncStateRepository.folderStatuses().stream()
                .filter(folder -> accountIds.contains(folder.accountId()))
                .toList();
    }
}
