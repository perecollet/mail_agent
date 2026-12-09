package dev.perecollet.mailagent.sync.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.time.Duration;
import java.time.Period;
import org.junit.jupiter.api.Test;

class SyncSettingsTest {

    @Test
    void keepsValidValues() {
        var settings = new SyncSettings(50, Period.ofMonths(6), 100_000, 10_485_760L, Duration.ofDays(7));

        assertThat(settings.batchSize()).isEqualTo(50);
        assertThat(settings.initialWindow()).isEqualTo(Period.ofMonths(6));
        assertThat(settings.maxBodyChars()).isEqualTo(100_000);
        assertThat(settings.maxAttachmentSizeBytes()).isEqualTo(10_485_760L);
    }

    @Test
    void rejectsANonPositiveBatchSize() {
        assertThatIllegalArgumentException().isThrownBy(() -> new SyncSettings(0, Period.ofDays(1), 1000, 1, Duration.ofDays(7)));
    }

    @Test
    void rejectsAMissingInitialWindow() {
        assertThatNullPointerException().isThrownBy(() -> new SyncSettings(50, null, 1000, 1, Duration.ofDays(7)));
    }

    @Test
    void rejectsAZeroOrNegativeInitialWindow() {
        assertThatIllegalArgumentException().isThrownBy(() -> new SyncSettings(50, Period.ZERO, 1000, 1, Duration.ofDays(7)));
        assertThatIllegalArgumentException().isThrownBy(() -> new SyncSettings(50, Period.ofDays(-1), 1000, 1, Duration.ofDays(7)));
    }

    @Test
    void rejectsANonPositiveMaxBodyChars() {
        assertThatIllegalArgumentException().isThrownBy(() -> new SyncSettings(50, Period.ofDays(1), 0, 1, Duration.ofDays(7)));
    }

    @Test
    void rejectsANonPositiveMaxAttachmentSize() {
        assertThatIllegalArgumentException().isThrownBy(() -> new SyncSettings(50, Period.ofDays(1), 1000, 0, Duration.ofDays(7)));
    }

    @Test
    void keepsTheFlagsWindow() {
        assertThat(new SyncSettings(50, Period.ofDays(1), 1000, 1, Duration.ofHours(12)).flagsWindow())
                .isEqualTo(Duration.ofHours(12));
    }

    @Test
    void rejectsAMissingFlagsWindow() {
        assertThatNullPointerException().isThrownBy(() -> new SyncSettings(50, Period.ofDays(1), 1000, 1, null));
    }

    @Test
    void rejectsANonPositiveFlagsWindow() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new SyncSettings(50, Period.ofDays(1), 1000, 1, Duration.ZERO));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new SyncSettings(50, Period.ofDays(1), 1000, 1, Duration.ofDays(-1)));
    }
}
