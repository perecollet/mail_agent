package dev.perecollet.mailagent.sync.adapter.out.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import dev.perecollet.mailagent.sync.domain.SyncFailureReason;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MicrometerSyncMetricsTest {

    private static final Instant FINISHED = Instant.parse("2026-11-20T10:00:00Z");

    private SimpleMeterRegistry registry;
    private MicrometerSyncMetrics metrics;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        metrics = new MicrometerSyncMetrics(registry, List.of("gmail", "icloud"));
    }

    @Test
    void preRegistersEveryAccountSeriesAtConstruction() {
        for (String account : List.of("gmail", "icloud")) {
            assertThat(timer(account, "success").count()).isZero();
            assertThat(timer(account, "failure").count()).isZero();
            for (SyncFailureReason reason : SyncFailureReason.values()) {
                assertThat(errors(account, reason.name().toLowerCase(Locale.ROOT)).count()).isZero();
            }
            assertThat(registry.get("mailagent.sync.reconcile.deleted").tag("account", account).counter().count())
                    .isZero();
            assertThat(lastSuccess(account)).isZero();
        }
        assertThat(registry.find("mailagent.sync.messages.fetched").meters())
                .as("the folder is only known after a pass").isEmpty();
    }

    @Test
    void recordsSuccessAndFailureDurationsInSeparateSeries() {
        metrics.accountSynced("gmail", Duration.ofSeconds(3), true, FINISHED);
        metrics.accountSynced("gmail", Duration.ofSeconds(5), false, FINISHED);
        metrics.accountSynced("gmail", Duration.ofSeconds(7), false, FINISHED);

        assertThat(timer("gmail", "success").count()).isOne();
        assertThat(timer("gmail", "success").totalTime(TimeUnit.SECONDS)).isEqualTo(3.0);
        assertThat(timer("gmail", "failure").count()).isEqualTo(2);
        assertThat(timer("icloud", "success").count()).isZero();
    }

    @Test
    void lastSuccessMovesOnlyOnSuccess() {
        metrics.accountSynced("gmail", Duration.ofSeconds(1), true, FINISHED);
        metrics.accountSynced("gmail", Duration.ofSeconds(1), false, FINISHED.plusSeconds(900));

        assertThat(lastSuccess("gmail")).isEqualTo(FINISHED.getEpochSecond());
        assertThat(registry.get("mailagent.sync.last.success").tag("account", "gmail").gauge().getId().getBaseUnit())
                .isEqualTo("seconds");

        metrics.accountSynced("gmail", Duration.ofSeconds(1), true, FINISHED.plusSeconds(1800));

        assertThat(lastSuccess("gmail")).isEqualTo(FINISHED.plusSeconds(1800).getEpochSecond());
        assertThat(lastSuccess("icloud")).isZero();
    }

    @Test
    void theGaugeSurvivesGarbageCollection() {
        metrics.accountSynced("gmail", Duration.ofSeconds(1), true, FINISHED);

        System.gc();

        assertThat(lastSuccess("gmail")).isEqualTo(FINISHED.getEpochSecond());
    }

    @Test
    void anAccountNotConfiguredIsRegisteredOnFirstUse() {
        metrics.accountSynced("other", Duration.ofSeconds(1), true, FINISHED);

        assertThat(lastSuccess("other")).isEqualTo(FINISHED.getEpochSecond());
    }

    @Test
    void countsFetchedMessagesPerAccountAndFolderIncludingZero() {
        metrics.messagesFetched("gmail", "INBOX", 0);

        assertThat(fetched("gmail", "INBOX").count()).as("0 registers the series").isZero();

        metrics.messagesFetched("gmail", "INBOX", 4);
        metrics.messagesFetched("gmail", "[Gmail]/Sent", 2);

        assertThat(fetched("gmail", "INBOX").count()).isEqualTo(4);
        assertThat(fetched("gmail", "[Gmail]/Sent").count()).isEqualTo(2);
    }

    @Test
    void countsErrorsPerReasonInLowerCase() {
        metrics.error("gmail", SyncFailureReason.AUTH);
        metrics.error("gmail", SyncFailureReason.TIMEOUT);
        metrics.error("gmail", SyncFailureReason.TIMEOUT);

        assertThat(errors("gmail", "auth").count()).isOne();
        assertThat(errors("gmail", "timeout").count()).isEqualTo(2);
        assertThat(errors("gmail", "connection").count()).isZero();
        assertThat(errors("gmail", "other").count()).isZero();
    }

    @Test
    void countsReconcileDeletionsIncludingZero() {
        metrics.reconcileDeleted("gmail", 0);
        metrics.reconcileDeleted("gmail", 3);

        assertThat(registry.get("mailagent.sync.reconcile.deleted").tag("account", "gmail").counter().count())
                .isEqualTo(3);
    }

    @Test
    void usesOnlyTheAllowedTagKeys() {
        metrics.accountSynced("gmail", Duration.ofSeconds(1), true, FINISHED);
        metrics.messagesFetched("gmail", "INBOX", 1);
        metrics.error("gmail", SyncFailureReason.OTHER);
        metrics.reconcileDeleted("gmail", 1);

        Set<String> keys = registry.getMeters().stream()
                .map(Meter::getId)
                .flatMap(id -> id.getTags().stream())
                .map(Tag::getKey)
                .collect(Collectors.toSet());
        assertThat(keys).containsExactlyInAnyOrder("account", "folder", "outcome", "reason");
        assertThat(registry.getMeters()).extracting(meter -> meter.getId().getName()).containsOnly(
                "mailagent.sync.duration", "mailagent.sync.messages.fetched", "mailagent.sync.errors",
                "mailagent.sync.last.success", "mailagent.sync.reconcile.deleted");
    }

    private Timer timer(String account, String outcome) {
        return registry.get("mailagent.sync.duration").tags("account", account, "outcome", outcome).timer();
    }

    private Counter errors(String account, String reason) {
        return registry.get("mailagent.sync.errors").tags("account", account, "reason", reason).counter();
    }

    private Counter fetched(String account, String folder) {
        return registry.get("mailagent.sync.messages.fetched").tags("account", account, "folder", folder).counter();
    }

    private double lastSuccess(String account) {
        return registry.get("mailagent.sync.last.success").tag("account", account).gauge().value();
    }
}
