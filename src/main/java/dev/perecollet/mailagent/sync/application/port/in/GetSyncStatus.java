package dev.perecollet.mailagent.sync.application.port.in;

import dev.perecollet.mailagent.sync.domain.FolderSyncStatus;
import java.util.List;

/** Reports the last sync of every stored folder and the latest failure of each kind of run that has not succeeded since ({@code /estado}). */
public interface GetSyncStatus {

    /** One entry per stored folder of a configured account, ordered by account and folder name. */
    List<FolderSyncStatus> folders();
}
