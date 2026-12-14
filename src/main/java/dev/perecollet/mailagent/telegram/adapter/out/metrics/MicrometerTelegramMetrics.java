package dev.perecollet.mailagent.telegram.adapter.out.metrics;

import dev.perecollet.mailagent.telegram.application.port.out.TelegramMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * {@link TelegramMetrics} on Micrometer (design §14): {@code mailagent.telegram.updates} tagged only with the
 * result. Every result is registered at construction, so the series exist before the first update.
 */
public class MicrometerTelegramMetrics implements TelegramMetrics {

    static final String UPDATES = "mailagent.telegram.updates";
    static final String RESULT = "result";

    private final Map<UpdateResult, Counter> counters = new EnumMap<>(UpdateResult.class);

    public MicrometerTelegramMetrics(MeterRegistry registry) {
        Objects.requireNonNull(registry, "registry");
        for (UpdateResult result : UpdateResult.values()) {
            counters.put(result, Counter.builder(UPDATES)
                    .description("Telegram updates processed by the bot, by result")
                    .tag(RESULT, result.name().toLowerCase(Locale.ROOT))
                    .register(registry));
        }
    }

    @Override
    public void updateProcessed(UpdateResult result) {
        counters.get(Objects.requireNonNull(result, "result")).increment();
    }
}
