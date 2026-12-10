package dev.perecollet.mailagent.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.perecollet.mailagent.mail.application.port.out.EmailQueryRepository;
import dev.perecollet.mailagent.mail.application.service.MailQueryService;
import dev.perecollet.mailagent.mail.domain.ImportancePolicy;
import dev.perecollet.mailagent.mail.domain.PrivacyPolicy;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class MailConfigTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(MailConfig.class, PropertiesConfig.class)
            .withPropertyValues(
                    "mailagent.accounts[0].id=test",
                    "mailagent.accounts[0].host=imap.example.org",
                    "mailagent.accounts[0].username=user",
                    "mailagent.accounts[0].password=not-a-secret",
                    "mailagent.accounts[0].addresses=user@example.org");

    @Test
    void withoutConfigurationNothingIsProtected() {
        contextRunner.run(context -> {
            assertThat(context.getBean(MailAgentProperties.class).privacy().excludedDomains()).isEmpty();
            assertThat(context.getBean(MailAgentProperties.class).privacy().excludedAddresses()).isEmpty();
            assertThat(context.getBean(PrivacyPolicy.class).isProtected("alerts@bank.example")).isFalse();
            assertThat(context).hasSingleBean(ImportancePolicy.class);
        });
    }

    @Test
    void bindsCommaSeparatedListsAsTheEnvironmentProvidesThem() {
        contextRunner
                .withPropertyValues(
                        "mailagent.privacy.excluded-domains=bank.example,health.example",
                        "mailagent.privacy.excluded-addresses=lawyer@firm.example")
                .run(context -> {
                    PrivacyPolicy policy = context.getBean(PrivacyPolicy.class);
                    assertThat(policy.isProtected("no-reply@mail.health.example")).isTrue();
                    assertThat(policy.isProtected("lawyer@firm.example")).isTrue();
                    assertThat(policy.isProtected("friend@example.org")).isFalse();
                    assertThat(context.getBean(MailAgentProperties.class).privacy().toString())
                            .isEqualTo("Privacy[excludedDomains=2, excludedAddresses=1]");
                });
    }

    @Test
    void emptyValuesBindToEmptyLists() {
        contextRunner
                .withPropertyValues(
                        "mailagent.privacy.excluded-domains=",
                        "mailagent.privacy.excluded-addresses=")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(MailAgentProperties.class).privacy().excludedDomains()).isEmpty();
                    assertThat(context.getBean(MailAgentProperties.class).privacy().excludedAddresses()).isEmpty();
                    assertThat(context.getBean(PrivacyPolicy.class).isProtected("a@bank.example")).isFalse();
                });
    }

    @Test
    void buildsTheQueryRepositoryAndServiceFromTheConfiguredAccounts() {
        contextRunner
                .withPropertyValues(
                        "mailagent.accounts[1].id=second",
                        "mailagent.accounts[1].host=imap.example.net",
                        "mailagent.accounts[1].username=user2",
                        "mailagent.accounts[1].password=not-a-secret",
                        "mailagent.accounts[1].addresses=other@example.net,alias@example.net")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(EmailQueryRepository.class);
                    assertThat(context).hasSingleBean(MailQueryService.class);
                });
    }

    @EnableConfigurationProperties(MailAgentProperties.class)
    static class PropertiesConfig {

        /** The repository only needs the client to exist; no query runs in this test. */
        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }

        @Bean
        JdbcClient jdbcClient() {
            return mock(JdbcClient.class);
        }
    }
}
