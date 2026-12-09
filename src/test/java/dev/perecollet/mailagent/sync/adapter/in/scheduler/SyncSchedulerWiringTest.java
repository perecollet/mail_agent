package dev.perecollet.mailagent.sync.adapter.in.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.perecollet.mailagent.config.SchedulingConfig;
import dev.perecollet.mailagent.sync.application.port.in.CleanupSyncRuns;
import dev.perecollet.mailagent.sync.application.port.in.ReconcileMailbox;
import dev.perecollet.mailagent.sync.application.port.in.SyncMailbox;
import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.MailAccounts;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * Wiring of the scheduler with the shipped {@code application.yaml}. The first run is pushed an hour away so that
 * no cycle fires (and no IMAP connection is attempted) while the context is up.
 */
class SyncSchedulerWiringTest {

    private final SyncMailbox syncMailbox = mock(SyncMailbox.class);

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withConfiguration(AutoConfigurations.of(TaskSchedulingAutoConfiguration.class))
            .withUserConfiguration(SchedulingConfig.class, SyncScheduler.class)
            .withBean(SyncMailbox.class, () -> syncMailbox)
            .withBean(ReconcileMailbox.class, () -> mock(ReconcileMailbox.class))
            .withBean(CleanupSyncRuns.class, () -> mock(CleanupSyncRuns.class))
            .withBean(MailAccounts.class, () -> new MailAccounts(List.of(new MailAccount(
                    "test", "imap.example.invalid", 993, true, "user@example.invalid", "not-a-secret",
                    List.of("user@example.invalid"), List.of("INBOX")))))
            .withPropertyValues("mailagent.sync.initial-delay=PT1H");

    @Test
    void theSchedulerExistsWhenSyncIsEnabledOrUnset() {
        contextRunner.run(context -> assertThat(context).hasSingleBean(SyncScheduler.class));
        contextRunner
                .withPropertyValues("mailagent.sync.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(SyncScheduler.class));
    }

    @Test
    void theSchedulerIsAbsentWhenSyncIsDisabled() {
        contextRunner
                .withPropertyValues("mailagent.sync.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(SyncScheduler.class));
    }

    @Test
    void jobsRunOnASingleThreadSoTheyNeverOverlap() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ThreadPoolTaskScheduler.class);
            assertThat(context.getBean(ThreadPoolTaskScheduler.class).getScheduledThreadPoolExecutor().getCorePoolSize()).isEqualTo(1);
            assertThat(context.getBean(ThreadPoolTaskScheduler.class).getThreadNamePrefix()).isEqualTo("sync-");
        });
    }

    @Test
    void noCycleFiresWhileTheContextIsUp() {
        contextRunner.run(context -> verifyNoInteractions(syncMailbox));
    }

    @Test
    void theCycleIsScheduledWithAFixedDelayFromConfiguration() throws Exception {
        Scheduled scheduled = SyncScheduler.class.getMethod("syncAll").getAnnotation(Scheduled.class);

        assertThat(scheduled.fixedDelayString()).isEqualTo("${mailagent.sync.interval}");
        assertThat(scheduled.initialDelayString()).isEqualTo("${mailagent.sync.initial-delay}");
        assertThat(scheduled.fixedRate()).isEqualTo(-1);
        assertThat(scheduled.fixedRateString()).isEmpty();
        assertThat(scheduled.cron()).isEmpty();
    }

    @Test
    void theReconciliationRunsDailyAtFourInTheConfiguredTimezone() throws Exception {
        Scheduled scheduled = SyncScheduler.class.getMethod("reconcileAll").getAnnotation(Scheduled.class);

        assertThat(scheduled.cron()).isEqualTo("${mailagent.sync.reconcile-cron}");
        assertThat(scheduled.zone()).isEqualTo("${mailagent.timezone}");
        assertThat(scheduled.fixedDelayString()).isEmpty();

        contextRunner.run(context -> {
            Environment environment = context.getEnvironment();
            ZoneId zone = ZoneId.of(environment.resolvePlaceholders(scheduled.zone()));
            CronExpression cron = CronExpression.parse(environment.resolvePlaceholders(scheduled.cron()));

            assertThat(zone).isEqualTo(ZoneId.of("Europe/Madrid"));
            // After 04:00 Madrid time the next run is 04:00 the next day, in local time across a DST change.
            assertThat(cron.next(ZonedDateTime.of(2026, 3, 28, 5, 0, 0, 0, zone)))
                    .isEqualTo(ZonedDateTime.of(2026, 3, 29, 4, 0, 0, 0, zone));
            assertThat(cron.next(ZonedDateTime.of(2026, 3, 29, 5, 0, 0, 0, zone)))
                    .isEqualTo(ZonedDateTime.of(2026, 3, 30, 4, 0, 0, 0, zone));
            assertThat(cron.next(ZonedDateTime.of(2026, 7, 1, 3, 0, 0, 0, zone)))
                    .isEqualTo(ZonedDateTime.of(2026, 7, 1, 4, 0, 0, 0, zone));
        });
    }

    @Test
    void theCronFollowsTheConfiguredTimezone() throws Exception {
        Scheduled scheduled = SyncScheduler.class.getMethod("reconcileAll").getAnnotation(Scheduled.class);

        contextRunner.withPropertyValues("mailagent.timezone=Asia/Tokyo").run(context ->
                assertThat(context.getEnvironment().resolvePlaceholders(scheduled.zone())).isEqualTo("Asia/Tokyo"));
    }
}
