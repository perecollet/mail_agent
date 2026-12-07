package dev.perecollet.mailagent.config;

import static org.assertj.core.api.Assertions.assertThat;

import dev.perecollet.mailagent.sync.application.service.SyncSettings;
import java.time.Period;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class SyncConfigTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(SyncConfig.class, PropertiesConfig.class)
            .withPropertyValues(
                    "mailagent.accounts[0].id=test",
                    "mailagent.accounts[0].host=imap.example.org",
                    "mailagent.accounts[0].username=user",
                    "mailagent.accounts[0].password=secret",
                    "mailagent.accounts[0].addresses=user@example.org");

    @Test
    void buildsSettingsFromTheDefaults() {
        contextRunner.run(context -> assertThat(context.getBean(SyncSettings.class))
                .isEqualTo(new SyncSettings(50, Period.ofMonths(6), 100_000, 10L * 1024 * 1024)));
    }

    @Test
    void buildsSettingsFromConfiguredValues() {
        contextRunner
                .withPropertyValues(
                        "mailagent.sync.batch-size=20",
                        "mailagent.sync.initial-window=P1M",
                        "mailagent.sync.max-body-chars=5000",
                        "mailagent.sync.max-attachment-size=2MB")
                .run(context -> assertThat(context.getBean(SyncSettings.class))
                        .isEqualTo(new SyncSettings(20, Period.ofMonths(1), 5000, 2L * 1024 * 1024)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"mailagent.sync.initial-window=P0D", "mailagent.sync.max-attachment-size=0B"})
    void failsToStartWithANonPositiveSetting(String property) {
        contextRunner.withPropertyValues(property).run(context -> assertThat(context)
                .hasFailed()
                .getFailure()
                .rootCause()
                .isInstanceOf(BindValidationException.class)
                .hasMessageContaining("must be positive"));
    }

    @EnableConfigurationProperties(MailAgentProperties.class)
    static class PropertiesConfig {
    }
}
