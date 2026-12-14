package dev.perecollet.mailagent.telegram.adapter.out.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import dev.perecollet.mailagent.telegram.application.port.out.TelegramMetrics.UpdateResult;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class MicrometerTelegramMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final MicrometerTelegramMetrics metrics = new MicrometerTelegramMetrics(registry);

    private double updates(String result) {
        return registry.get(MicrometerTelegramMetrics.UPDATES).tag("result", result).counter().count();
    }

    @Test
    void registersEveryResultUpFront() {
        assertThat(registry.get(MicrometerTelegramMetrics.UPDATES).counters())
                .extracting(c -> c.getId().getTag("result"))
                .containsExactlyInAnyOrder("handled", "ignored", "rejected_allowlist", "error");
    }

    @Test
    void countsEachResultUnderItsTag() {
        metrics.updateProcessed(UpdateResult.HANDLED);
        metrics.updateProcessed(UpdateResult.HANDLED);
        metrics.updateProcessed(UpdateResult.IGNORED);
        metrics.updateProcessed(UpdateResult.REJECTED_ALLOWLIST);
        metrics.updateProcessed(UpdateResult.ERROR);

        assertThat(updates("handled")).isEqualTo(2);
        assertThat(updates("ignored")).isEqualTo(1);
        assertThat(updates("rejected_allowlist")).isEqualTo(1);
        assertThat(updates("error")).isEqualTo(1);
        assertThat(registry.getMeters()).flatExtracting(meter -> meter.getId().getTags())
                .extracting(tag -> tag.getKey()).containsOnly("result");
    }
}
