package dev.perecollet.mailagent.config;

import static org.assertj.core.api.Assertions.assertThat;

import dev.perecollet.mailagent.mail.domain.ImportancePolicy;
import dev.perecollet.mailagent.mail.domain.PrivacyPolicy;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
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

    @EnableConfigurationProperties(MailAgentProperties.class)
    static class PropertiesConfig {
    }
}
