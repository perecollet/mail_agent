package dev.perecollet.mailagent.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.perecollet.mailagent.agent.application.tools.ToolDefinition;
import dev.perecollet.mailagent.agent.application.tools.ToolRegistry;
import dev.perecollet.mailagent.mail.application.service.MailQueryService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

class AgentToolConfigTest {

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(MailAgentProperties.class)
    static class MailStub {

        @Bean
        MailQueryService mailQueryService() {
            return mock(MailQueryService.class);
        }
    }

    @Test
    void theRegistryOffersEveryToolWithTheConfiguredAccounts() {
        new ApplicationContextRunner()
                .withUserConfiguration(AgentToolConfig.class, MailStub.class)
                .withPropertyValues(
                        "mailagent.accounts[0].id=gmail",
                        "mailagent.accounts[0].host=imap.example.org",
                        "mailagent.accounts[0].username=user",
                        "mailagent.accounts[0].password=not-a-secret",
                        "mailagent.accounts[0].addresses=user@example.org",
                        "mailagent.accounts[1].id=icloud",
                        "mailagent.accounts[1].host=imap.example.net",
                        "mailagent.accounts[1].username=user",
                        "mailagent.accounts[1].password=not-a-secret",
                        "mailagent.accounts[1].addresses=user@example.net")
                .run(context -> {
                    ToolRegistry registry = context.getBean(ToolRegistry.class);
                    assertThat(registry.definitions()).hasSize(5);
                    ToolDefinition search = registry.definitions().getFirst();
                    assertThat(search.inputSchema().path("properties").path("account").path("enum").toString())
                            .isEqualTo("[\"gmail\",\"icloud\"]");
                });
    }
}
