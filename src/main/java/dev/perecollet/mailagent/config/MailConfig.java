package dev.perecollet.mailagent.config;

import dev.perecollet.mailagent.mail.domain.ImportancePolicy;
import dev.perecollet.mailagent.mail.domain.PrivacyPolicy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the mail context from {@code mailagent.*}. Domain classes stay free of Spring; they are built here. */
@Configuration(proxyBeanMethods = false)
public class MailConfig {

    @Bean
    PrivacyPolicy privacyPolicy(MailAgentProperties properties) {
        MailAgentProperties.Privacy privacy = properties.privacy();
        return new PrivacyPolicy(privacy.excludedDomains(), privacy.excludedAddresses());
    }

    @Bean
    ImportancePolicy importancePolicy() {
        return new ImportancePolicy();
    }
}
