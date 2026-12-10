package dev.perecollet.mailagent.config;

import dev.perecollet.mailagent.agent.application.tools.MailTools;
import dev.perecollet.mailagent.agent.application.tools.ToolRegistry;
import dev.perecollet.mailagent.mail.application.service.MailQueryService;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the agent tools (design §7): every tool of {@link MailTools} over the mail query use cases, with the
 * configured account ids as the {@code enum} of each {@code account} parameter. Building the registry loads and
 * checks every tool definition, so a broken definition fails startup.
 */
@Configuration(proxyBeanMethods = false)
public class AgentToolConfig {

    @Bean
    ToolRegistry toolRegistry(MailQueryService mail, MailAgentProperties properties) {
        List<String> accountIds = properties.accounts().stream().map(MailAgentProperties.Account::id).toList();
        return new ToolRegistry(MailTools.of(mail, mail, mail, mail, mail), accountIds);
    }
}
