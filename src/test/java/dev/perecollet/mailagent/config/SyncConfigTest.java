package dev.perecollet.mailagent.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.perecollet.mailagent.sync.adapter.out.imap.AttachmentFetcher;
import dev.perecollet.mailagent.sync.adapter.out.metrics.MicrometerSyncMetrics;
import dev.perecollet.mailagent.sync.application.port.in.SyncMailbox;
import dev.perecollet.mailagent.sync.application.port.out.EmailStore;
import dev.perecollet.mailagent.sync.application.port.out.MailServerReader;
import dev.perecollet.mailagent.sync.application.port.out.SyncMetrics;
import dev.perecollet.mailagent.sync.application.port.out.SyncStateRepository;
import dev.perecollet.mailagent.sync.application.service.MailboxSyncService;
import dev.perecollet.mailagent.sync.application.service.SyncSettings;
import dev.perecollet.mailagent.sync.domain.HtmlTextConverter;
import dev.perecollet.mailagent.sync.domain.MailAccounts;
import dev.perecollet.mailagent.telegram.application.port.out.AttachmentDownloader;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Period;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class SyncConfigTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(SyncConfig.class, ClockConfig.class, PropertiesConfig.class)
            .withBean(HtmlTextConverter.class, () -> mock(HtmlTextConverter.class))
            .withBean(MailServerReader.class, () -> mock(MailServerReader.class))
            .withBean(EmailStore.class, () -> mock(EmailStore.class))
            .withBean(SyncStateRepository.class, () -> mock(SyncStateRepository.class))
            .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
            .withPropertyValues(
                    "mailagent.accounts[0].id=test",
                    "mailagent.accounts[0].host=imap.example.org",
                    "mailagent.accounts[0].username=user",
                    "mailagent.accounts[0].password=secret",
                    "mailagent.accounts[0].addresses=user@example.org");

    @Test
    void theAttachmentDownloaderIsTheImapFetcher() {
        contextRunner.run(context -> assertThat(context.getBean(AttachmentDownloader.class))
                .isInstanceOf(AttachmentFetcher.class));
    }

    @Test
    void theSyncMetricsAreOnMicrometerWithEveryConfiguredAccountPreRegistered() {
        contextRunner.run(context -> {
            assertThat(context.getBean(SyncMetrics.class)).isInstanceOf(MicrometerSyncMetrics.class);
            assertThat(context.getBean(MeterRegistry.class).find("mailagent.sync.last.success")
                    .tag("account", "test").gauge()).isNotNull();
        });
    }

    @Test
    void buildsSettingsFromTheDefaults() {
        contextRunner.run(context -> assertThat(context.getBean(SyncSettings.class))
                .isEqualTo(new SyncSettings(50, Period.ofMonths(6), 100_000, 10L * 1024 * 1024, Duration.ofDays(7), Duration.ofDays(30))));
    }

    @Test
    void buildsSettingsFromConfiguredValues() {
        contextRunner
                .withPropertyValues(
                        "mailagent.sync.batch-size=20",
                        "mailagent.sync.initial-window=P1M",
                        "mailagent.sync.max-body-chars=5000",
                        "mailagent.sync.max-attachment-size=2MB",
                        "mailagent.sync.flags-window=PT12H",
                        "mailagent.sync.run-retention=PT48H")
                .run(context -> assertThat(context.getBean(SyncSettings.class))
                        .isEqualTo(new SyncSettings(20, Period.ofMonths(1), 5000, 2L * 1024 * 1024, Duration.ofHours(12), Duration.ofHours(48))));
    }

    @Test
    void mapsConfiguredAccountsKeepingTheirOrderAndAddresses() {
        contextRunner
                .withPropertyValues(
                        "mailagent.accounts[1].id=second",
                        "mailagent.accounts[1].host=imap.example.com",
                        "mailagent.accounts[1].ssl=false",
                        "mailagent.accounts[1].port=143",
                        "mailagent.accounts[1].username=other",
                        "mailagent.accounts[1].password=other-secret",
                        "mailagent.accounts[1].addresses=other@example.org,alias@example.org",
                        "mailagent.accounts[1].folders=INBOX,Archive")
                .run(context -> {
                    MailAccounts accounts = context.getBean(MailAccounts.class);

                    assertThat(accounts.ids()).containsExactly("test", "second");
                    assertThat(accounts.all().get(0).folders()).containsExactly("INBOX", "\\Sent");
                    assertThat(accounts.all().get(0).port()).isEqualTo(993);
                    assertThat(accounts.all().get(0).ssl()).isTrue();
                    assertThat(accounts.all().get(1)).satisfies(second -> {
                        assertThat(second.host()).isEqualTo("imap.example.com");
                        assertThat(second.port()).isEqualTo(143);
                        assertThat(second.ssl()).isFalse();
                        assertThat(second.addresses()).containsExactly("other@example.org", "alias@example.org");
                        assertThat(second.folders()).containsExactly("INBOX", "Archive");
                    });
                    assertThat(accounts.ownAddresses().contains("alias@example.org")).isTrue();
                });
    }

    @Test
    void failsToStartWithDuplicateAccountIds() {
        contextRunner
                .withPropertyValues(
                        "mailagent.accounts[1].id=test",
                        "mailagent.accounts[1].host=imap.example.com",
                        "mailagent.accounts[1].username=other",
                        "mailagent.accounts[1].password=other-secret",
                        "mailagent.accounts[1].addresses=other@example.org")
                .run(context -> assertThat(context)
                        .hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("Duplicate account id"));
    }

    @Test
    void exposesTheSyncUseCase() {
        contextRunner.run(context -> assertThat(context.getBean(SyncMailbox.class))
                .isInstanceOf(MailboxSyncService.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"mailagent.sync.initial-window=P0D", "mailagent.sync.max-attachment-size=0B"})
    void failsToStartWithANonPositiveSetting(String property) {
        contextRunner.withPropertyValues(property).run(context -> assertThat(context)
                .hasFailed()
                .getFailure()
                .rootCause()
                .isInstanceOf(BindValidationException.class)
                .hasMessageContaining("must be positive"));
    }

    @EnableConfigurationProperties(MailAgentProperties.class)
    static class PropertiesConfig {
    }
}
