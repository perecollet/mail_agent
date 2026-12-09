package dev.perecollet.mailagent.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The application clock, in {@code mailagent.timezone}. Tests replace it with a fixed clock. */
@Configuration(proxyBeanMethods = false)
public class ClockConfig {

    @Bean
    Clock clock(MailAgentProperties properties) {
        return Clock.system(properties.timezone());
    }
}
