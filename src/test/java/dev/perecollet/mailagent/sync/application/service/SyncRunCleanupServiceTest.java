package dev.perecollet.mailagent.sync.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.perecollet.mailagent.sync.application.port.out.SyncStateRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.Period;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class SyncRunCleanupServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-20T04:00:00Z"), ZoneOffset.UTC);

    @Mock
    private SyncStateRepository syncState;

    @Test
    void deletesRunsOlderThanNowMinusTheRetentionAndReturnsTheCount() {
        SyncSettings settings =
                new SyncSettings(50, Period.ofMonths(6), 100_000, 1_000_000, Duration.ofDays(7), Duration.ofDays(30));
        when(syncState.deleteRunsBefore(Instant.parse("2026-10-21T04:00:00Z"))).thenReturn(42);

        int deleted = new SyncRunCleanupService(syncState, settings, CLOCK).cleanup();

        assertThat(deleted).isEqualTo(42);
        verify(syncState).deleteRunsBefore(Instant.parse("2026-10-21T04:00:00Z"));
    }

    @Test
    void theRetentionComesFromTheSettings() {
        SyncSettings settings =
                new SyncSettings(50, Period.ofMonths(6), 100_000, 1_000_000, Duration.ofDays(7), Duration.ofHours(36));

        new SyncRunCleanupService(syncState, settings, CLOCK).cleanup();

        verify(syncState).deleteRunsBefore(Instant.parse("2026-11-18T16:00:00Z"));
    }
}
