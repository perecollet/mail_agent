package dev.perecollet.mailagent.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import java.time.Period;
import java.time.ZoneId;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("mailagent")
public record MailAgentProperties(
        @NotEmpty List<@Valid Account> accounts,
        @Valid @DefaultValue Sync sync,
        @Valid @DefaultValue Privacy privacy,
        @NotNull @DefaultValue("Europe/Madrid") ZoneId timezone) {

    public record Account(
            @NotBlank @Pattern(regexp = "[a-z0-9-]{1,32}") String id,
            @NotBlank String host,
            @DefaultValue("993") @Min(1) @Max(65535) int port,
            @DefaultValue("true") boolean ssl,
            @NotBlank String username,
            @NotBlank String password,
            @NotEmpty List<@NotBlank String> addresses,
            @DefaultValue({"INBOX", "\\Sent"}) @NotEmpty List<@NotBlank String> folders) {

        /** Never print the password: these records end up in logs and startup failure reports. */
        @Override
        public String toString() {
            return "Account[id=%s, host=%s, port=%d, ssl=%s, username=%s, password=***, addresses=%s, folders=%s]"
                    .formatted(id, host, port, ssl, username, addresses, folders);
        }
    }

    public record Sync(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("PT10S") Duration initialDelay,
            @DefaultValue("PT15M") Duration interval,
            @DefaultValue("P6M") Period initialWindow,
            @DefaultValue("50") @Min(1) @Max(500) int batchSize,
            @DefaultValue("P7D") Duration flagsWindow,
            @DefaultValue("0 0 4 * * *") String reconcileCron,
            @DefaultValue("P30D") Duration runRetention,
            @DefaultValue("PT30S") Duration imapTimeout,
            @DefaultValue("100000") @Min(1000) int maxBodyChars,
            @DefaultValue("10MB") @NotNull DataSize maxAttachmentSize) {

        @AssertTrue(message = "interval must be positive")
        public boolean isIntervalPositive() {
            return interval != null && !interval.isZero() && !interval.isNegative();
        }

        @AssertTrue(message = "flags-window must be positive")
        public boolean isFlagsWindowPositive() {
            return flagsWindow != null && !flagsWindow.isZero() && !flagsWindow.isNegative();
        }

        @AssertTrue(message = "run-retention must be positive")
        public boolean isRunRetentionPositive() {
            return runRetention != null && !runRetention.isZero() && !runRetention.isNegative();
        }

        @AssertTrue(message = "reconcile-cron must be a valid cron expression")
        public boolean isReconcileCronValid() {
            return reconcileCron != null && CronExpression.isValidExpression(reconcileCron);
        }

        @AssertTrue(message = "initial-delay must not be negative")
        public boolean isInitialDelayNotNegative() {
            return initialDelay != null && !initialDelay.isNegative();
        }

        @AssertTrue(message = "initial-window must be positive")
        public boolean isInitialWindowPositive() {
            return initialWindow != null && !initialWindow.isZero() && !initialWindow.isNegative();
        }

        @AssertTrue(message = "max-attachment-size must be positive")
        public boolean isMaxAttachmentSizePositive() {
            return maxAttachmentSize != null && maxAttachmentSize.toBytes() > 0;
        }
    }

    /**
     * Protected senders (design D6): indexed, but their content, sender and subject never reach the Claude API.
     * Entries are normalized by {@code PrivacyPolicy}; a domain covers its subdomains.
     */
    public record Privacy(List<String> excludedDomains, List<String> excludedAddresses) {

        public Privacy {
            excludedDomains = excludedDomains == null ? List.of() : List.copyOf(excludedDomains);
            excludedAddresses = excludedAddresses == null ? List.of() : List.copyOf(excludedAddresses);
        }

        /** Counts only: the lists are personal data. */
        @Override
        public String toString() {
            return "Privacy[excludedDomains=%d, excludedAddresses=%d]"
                    .formatted(excludedDomains.size(), excludedAddresses.size());
        }
    }
}
