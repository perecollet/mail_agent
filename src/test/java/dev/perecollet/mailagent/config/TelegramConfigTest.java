package dev.perecollet.mailagent.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.perecollet.mailagent.agent.application.port.in.AskAgent;
import dev.perecollet.mailagent.agent.application.port.in.GetSpending;
import dev.perecollet.mailagent.agent.application.port.in.ResetConversation;
import dev.perecollet.mailagent.mail.application.port.in.LocateAttachment;
import dev.perecollet.mailagent.mail.application.port.in.ViewEmail;
import dev.perecollet.mailagent.sync.application.port.in.GetSyncStatus;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader;
import dev.perecollet.mailagent.telegram.adapter.in.bot.TelegramBotRunner;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The bot is never started here: these contexts either disable it or fail before it is created. */
class TelegramConfigTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(AgentStub.class, TelegramConfig.class);

    @Test
    void createsNoBotWhenDisabled() {
        contextRunner.withPropertyValues("mailagent.telegram.enabled=false").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(TelegramBotRunner.class);
        });
    }

    @Test
    void failsToStartWhenEnabledWithoutAToken() {
        contextRunner.withPropertyValues("mailagent.telegram.allowed-chat-ids=1001").run(context -> assertThat(context)
                .hasFailed()
                .getFailure()
                .rootCause()
                .isInstanceOf(BindValidationException.class)
                .hasMessageContaining("bot-token"));
    }

    @Test
    void failsToStartWhenEnabledWithoutAnAllowlist() {
        contextRunner.withPropertyValues("mailagent.telegram.bot-token=123:not-a-real-token").run(context ->
                assertThat(context)
                        .hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(BindValidationException.class)
                        .hasMessageContaining("allowed-chat-ids"));
    }

    @Test
    void bindsTheAllowlistFromACommaSeparatedList() {
        new ApplicationContextRunner().withUserConfiguration(PropertiesOnly.class)
                .withPropertyValues("mailagent.telegram.enabled=false",
                        "mailagent.telegram.allowed-chat-ids=1001,-1002")
                .run(context -> assertThat(context.getBean(TelegramProperties.class).allowedChatIds())
                        .containsExactlyInAnyOrder(1001L, -1002L));
    }

    @Test
    void neverPrintsTheToken() {
        var properties = new TelegramProperties(true, "123:secret-token", Set.of(1L));

        assertThat(properties.toString()).doesNotContain("secret-token").contains("botToken=***");
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(TelegramProperties.class)
    static class AgentStub {

        @Bean
        AskAgent askAgent() {
            return mock(AskAgent.class);
        }

        @Bean
        ResetConversation resetConversation() {
            return mock(ResetConversation.class);
        }

        @Bean
        GetSpending getSpending() {
            return mock(GetSpending.class);
        }

        @Bean
        GetSyncStatus getSyncStatus() {
            return mock(GetSyncStatus.class);
        }

        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }

        @Bean
        ViewEmail viewEmail() {
            return mock(ViewEmail.class);
        }

        @Bean
        LocateAttachment locateAttachment() {
            return mock(LocateAttachment.class);
        }

        @Bean
        AttachmentDownloader attachmentDownloader() {
            return mock(AttachmentDownloader.class);
        }

        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(TelegramProperties.class)
    static class PropertiesOnly {
    }
}
