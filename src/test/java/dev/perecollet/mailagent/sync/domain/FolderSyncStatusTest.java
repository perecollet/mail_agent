package dev.perecollet.mailagent.sync.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.perecollet.mailagent.sync.domain.FolderSyncStatus.FailedRun;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class FolderSyncStatusTest {

    private static final Instant AT = Instant.parse("2026-03-01T09:00:00Z");

    @Test
    void copiesTheFailures() {
        List<FailedRun> failures = new ArrayList<>(List.of(new FailedRun(SyncKind.FLAGS, AT, "Timeout")));
        FolderSyncStatus status = new FolderSyncStatus("test", "INBOX", AT, failures);

        failures.clear();

        assertThat(status.failures()).hasSize(1);
    }

    @Test
    void rejectsTwoFailuresOfTheSameKind() {
        List<FailedRun> failures =
                List.of(new FailedRun(SyncKind.FLAGS, AT, "a"), new FailedRun(SyncKind.FLAGS, AT, "b"));

        assertThatThrownBy(() -> new FolderSyncStatus("test", "INBOX", AT, failures))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aFailedRunNeedsAnErrorMessage() {
        assertThatThrownBy(() -> new FailedRun(SyncKind.FLAGS, AT, " ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FailedRun(SyncKind.FLAGS, AT, null)).isInstanceOf(NullPointerException.class);
    }
}
