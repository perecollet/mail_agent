package dev.perecollet.mailagent.sync.adapter.in.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.perecollet.mailagent.config.SchedulingConfig;
import dev.perecollet.mailagent.sync.application.port.in.SyncMailbox;
import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.MailAccounts;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.annotation.Scheduled;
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
    void theCycleIsScheduledWithAFixedDelayFromConfiguration() {
        Scheduled scheduled = scheduledMethod().getAnnotation(Scheduled.class);

        assertThat(scheduled.fixedDelayString()).isEqualTo("${mailagent.sync.interval}");
        assertThat(scheduled.initialDelayString()).isEqualTo("${mailagent.sync.initial-delay}");
        assertThat(scheduled.fixedRate()).isEqualTo(-1);
        assertThat(scheduled.fixedRateString()).isEmpty();
        assertThat(scheduled.cron()).isEmpty();
    }

    private static Method scheduledMethod() {
        List<Method> methods = Arrays.stream(SyncScheduler.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(Scheduled.class))
                .toList();
        assertThat(methods).hasSize(1);
        return methods.getFirst();
    }
}
