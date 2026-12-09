package dev.perecollet.mailagent.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Enables {@code @Scheduled} jobs. The scheduler has a single thread ({@code spring.task.scheduling.pool.size: 1})
 * and virtual threads stay disabled, so sync and reconciliation never overlap (design D9).
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SchedulingConfig {
}
