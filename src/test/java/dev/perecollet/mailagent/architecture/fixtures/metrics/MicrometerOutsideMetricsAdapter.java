package dev.perecollet.mailagent.architecture.fixtures.metrics;

import io.micrometer.core.instrument.MeterRegistry;

/** Violates MICROMETER_ONLY_IN_METRICS_ADAPTERS: Micrometer outside an adapter.out.metrics package and config. */
public class MicrometerOutsideMetricsAdapter {

    private MeterRegistry registry;
}
