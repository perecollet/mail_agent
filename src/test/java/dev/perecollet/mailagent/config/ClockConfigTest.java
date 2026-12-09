package dev.perecollet.mailagent.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ClockConfigTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(ClockConfig.class, PropertiesConfig.class)
            .withPropertyValues(
                    "mailagent.accounts[0].id=test",
                    "mailagent.accounts[0].host=imap.example.invalid",
                    "mailagent.accounts[0].username=user",
                    "mailagent.accounts[0].password=not-a-secret",
                    "mailagent.accounts[0].addresses=user@example.invalid");

    @Test
    void usesTheDefaultTimezone() {
        contextRunner.run(context ->
                assertThat(context.getBean(Clock.class).getZone()).isEqualTo(ZoneId.of("Europe/Madrid")));
    }

    @Test
    void usesTheConfiguredTimezone() {
        contextRunner.withPropertyValues("mailagent.timezone=Asia/Tokyo").run(context -> {
            Clock clock = context.getBean(Clock.class);

            assertThat(clock.getZone()).isEqualTo(ZoneId.of("Asia/Tokyo"));
            assertThat(clock.instant()).isNotNull();
        });
    }

    @Test
    void anUnknownTimezoneFailsToStart() {
        contextRunner
                .withPropertyValues("mailagent.timezone=Nowhere/Invented")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void aTestCanReplaceItWithAFixedClock() {
        Clock fixed = Clock.fixed(Instant.parse("2026-03-01T09:00:00Z"), ZoneOffset.UTC);

        contextRunner
                .withBean("fixedClock", Clock.class, () -> fixed, definition -> definition.setPrimary(true))
                .run(context -> assertThat(context.getBean(Clock.class)).isSameAs(fixed));
    }

    @EnableConfigurationProperties(MailAgentProperties.class)
    static class PropertiesConfig {
    }
}
