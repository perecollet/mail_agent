package dev.perecollet.mailagent.sync.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.perecollet.mailagent.sync.application.port.out.SyncStateRepository;
import dev.perecollet.mailagent.sync.domain.FolderSyncStatus;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SyncStatusServiceTest {

    @Test
    void returnsTheStoredFoldersOfConfiguredAccountsOnly() {
        SyncStateRepository repository = mock(SyncStateRepository.class);
        FolderSyncStatus configured = new FolderSyncStatus("test", "INBOX", null, List.of());
        FolderSyncStatus removed = new FolderSyncStatus("removed", "INBOX", null, List.of());
        when(repository.folderStatuses()).thenReturn(List.of(removed, configured));

        assertThat(new SyncStatusService(repository, Set.of("test")).folders()).containsExactly(configured);
    }
}
