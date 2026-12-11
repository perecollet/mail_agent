package dev.perecollet.mailagent.config;

import dev.perecollet.mailagent.mail.adapter.out.persistence.JdbcEmailQueryRepository;
import dev.perecollet.mailagent.mail.application.port.out.EmailQueryRepository;
import dev.perecollet.mailagent.mail.application.service.MailQueryService;
import dev.perecollet.mailagent.mail.domain.ImportancePolicy;
import dev.perecollet.mailagent.mail.domain.PrivacyPolicy;
import java.time.Clock;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Wires the mail context from {@code mailagent.*}: the privacy and importance policies, the JDBC query repository
 * and the query use cases. Domain and application classes stay free of Spring; they are built here.
 */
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

    /** "The user" is every address of every configured account (design D7, direct recipient). */
    @Bean
    EmailQueryRepository emailQueryRepository(
            JdbcClient jdbcClient, MailAgentProperties properties, PrivacyPolicy privacy) {
        List<String> ownAddresses = properties.accounts().stream()
                .flatMap(account -> account.addresses().stream())
                .toList();
        return new JdbcEmailQueryRepository(jdbcClient, ownAddresses, privacy);
    }

    /** One service implements SearchEmails, GetEmail, GetThread, FindUnanswered and GetDayDigest. */
    @Bean
    MailQueryService mailQueryService(
            EmailQueryRepository repository, PrivacyPolicy privacy, ImportancePolicy importance, Clock clock) {
        return new MailQueryService(repository, privacy, importance, clock);
    }
}
