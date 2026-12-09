package dev.perecollet.mailagent.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class SyncSchedulePropertiesTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class)
            .withPropertyValues(
                    "mailagent.accounts[0].id=test",
                    "mailagent.accounts[0].host=imap.example.invalid",
                    "mailagent.accounts[0].username=user",
                    "mailagent.accounts[0].password=not-a-secret",
                    "mailagent.accounts[0].addresses=user@example.invalid");

    @Test
    void defaultsAreAFifteenMinuteIntervalAndATenSecondInitialDelay() {
        contextRunner.run(context -> {
            MailAgentProperties.Sync sync = context.getBean(MailAgentProperties.class).sync();

            assertThat(sync.interval()).isEqualTo(Duration.ofMinutes(15));
            assertThat(sync.initialDelay()).isEqualTo(Duration.ofSeconds(10));
        });
    }

    @Test
    void acceptsAZeroInitialDelay() {
        contextRunner.withPropertyValues("mailagent.sync.initial-delay=PT0S").run(context ->
                assertThat(context.getBean(MailAgentProperties.class).sync().initialDelay()).isZero());
    }

    @Test
    void defaultsAreADailyCronAtFourAndThirtyDaysOfRetention() {
        contextRunner.run(context -> {
            MailAgentProperties.Sync sync = context.getBean(MailAgentProperties.class).sync();

            assertThat(sync.reconcileCron()).isEqualTo("0 0 4 * * *");
            assertThat(sync.runRetention()).isEqualTo(Duration.ofDays(30));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"not a cron", "0 0 4 * *", "0 0 25 * * *", ""})
    void failsToStartWithAnInvalidReconcileCron(String cron) {
        contextRunner.withPropertyValues("mailagent.sync.reconcile-cron=" + cron).run(context -> assertThat(context)
                .hasFailed()
                .getFailure()
                .rootCause()
                .isInstanceOf(BindValidationException.class)
                .hasMessageContaining("reconcile-cron"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "-P1D"})
    void failsToStartWithANonPositiveRunRetention(String retention) {
        contextRunner.withPropertyValues("mailagent.sync.run-retention=" + retention).run(context -> assertThat(context)
                .hasFailed()
                .getFailure()
                .rootCause()
                .isInstanceOf(BindValidationException.class)
                .hasMessageContaining("run-retention"));
    }

    @ParameterizedTest
    @CsvSource({
        "mailagent.sync.interval=PT0S, interval",
        "mailagent.sync.interval=-PT1M, interval",
        "mailagent.sync.initial-delay=-PT1S, initial-delay",
        "mailagent.sync.flags-window=PT0S, flags-window",
        "mailagent.sync.flags-window=-P1D, flags-window"
    })
    void failsToStartWithAnInvalidSchedule(String property, String name) {
        contextRunner.withPropertyValues(property).run(context -> assertThat(context)
                .hasFailed()
                .getFailure()
                .rootCause()
                .isInstanceOf(BindValidationException.class)
                .hasMessageContaining(name));
    }

    @EnableConfigurationProperties(MailAgentProperties.class)
    static class PropertiesConfig {
    }
}
