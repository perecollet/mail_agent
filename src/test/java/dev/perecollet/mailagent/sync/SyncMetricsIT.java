package dev.perecollet.mailagent.sync;

import static org.assertj.core.api.Assertions.assertThat;

import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.user.GreenMailUser;
import com.icegreen.greenmail.util.ServerSetupTest;
import dev.perecollet.mailagent.TestcontainersConfiguration;
import dev.perecollet.mailagent.sync.adapter.out.imap.GreenMailImapSettings;
import dev.perecollet.mailagent.sync.adapter.out.imap.ImapSettings;
import dev.perecollet.mailagent.sync.application.port.in.SyncMailbox;
import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.MailAccounts;
import dev.perecollet.mailagent.sync.domain.SyncRunResult;
import jakarta.mail.Flags;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Design §14 end to end: a real sync against GreenMail is scraped from {@code /actuator/prometheus} with the
 * documented names and the {@code application} tag, nothing seeded (sender, subject, login, password) appears in the
 * scrape, only {@code health} and {@code prometheus} are exposed, and the server is left unchanged.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "mailagent.sync.enabled=false")
@AutoConfigureMockMvc
@AutoConfigureMetrics
class SyncMetricsIT {

    @RegisterExtension
    static final GreenMailExtension GREEN_MAIL =
            new GreenMailExtension(ServerSetupTest.IMAP.dynamicPort()).withPerMethodLifecycle(false);

    private static final String ADDRESS = "owner@example.com";
    private static final String LOGIN = "metrics-login-marker";
    private static final String PASSWORD = "metrics-password-marker";
    private static final String SENDER = "protected-sender@example.net";
    private static final String SUBJECT = "Invented subject marker";

    @DynamicPropertySource
    static void account(DynamicPropertyRegistry registry) {
        registry.add("mailagent.accounts[0].id", () -> "test");
        registry.add("mailagent.accounts[0].host", () -> "127.0.0.1");
        registry.add("mailagent.accounts[0].port", () -> GREEN_MAIL.getImap().getPort());
        registry.add("mailagent.accounts[0].ssl", () -> "false");
        registry.add("mailagent.accounts[0].username", () -> LOGIN);
        registry.add("mailagent.accounts[0].password", () -> PASSWORD);
        registry.add("mailagent.accounts[0].addresses", () -> ADDRESS);
        registry.add("mailagent.accounts[0].folders", () -> "INBOX");
        registry.add("mailagent.privacy.excluded-addresses", () -> SENDER);
    }

    /** GreenMail serves plain IMAP without STARTTLS, which production settings refuse. */
    @TestBean
    private ImapSettings imapSettings;

    static ImapSettings imapSettings() {
        return GreenMailImapSettings.withoutStartTls();
    }

    @Autowired
    private SyncMailbox syncMailbox;

    @Autowired
    private MailAccounts accounts;

    @Autowired
    private MockMvcTester mvc;

    @Test
    void aSyncIsScrapedWithTheDocumentedNamesAndNothingFromTheMailbox() throws Exception {
        GreenMailUser user = GREEN_MAIL.setUser(ADDRESS, LOGIN, PASSWORD);
        user.deliver(message());
        MailAccount account = accounts.find("test").orElseThrow();

        assertThat(syncMailbox.syncAccount(account)).isNotEmpty().allMatch(SyncRunResult::succeeded);

        MvcTestResult scrape = mvc.get().uri("/actuator/prometheus").exchange();
        assertThat(scrape).hasStatus(HttpStatus.OK);
        String body = scrape.getResponse().getContentAsString();

        assertThat(body)
                .contains("mailagent_sync_messages_fetched_total{account=\"test\",application=\"mail-agent\","
                        + "folder=\"INBOX\"} 1.0")
                .containsPattern("mailagent_sync_duration_seconds_count\\{[^}]*outcome=\"success\"[^}]*} 1")
                .containsPattern("mailagent_sync_duration_seconds_bucket\\{")
                .contains("mailagent_sync_last_success_seconds{")
                .contains("mailagent_sync_errors_total{")
                .contains("mailagent_sync_reconcile_deleted_total{")
                .doesNotContain(SENDER, SUBJECT, LOGIN, PASSWORD, ADDRESS);
        List<String> samples = body.lines().filter(line -> line.startsWith("mailagent_")).toList();
        assertThat(samples).isNotEmpty().allMatch(line -> line.contains("application=\"mail-agent\""));
        assertThat(samples).filteredOn(line -> line.contains("_bucket{"))
                .allMatch(line -> line.startsWith("mailagent_sync_duration_seconds_bucket{")
                        || line.startsWith("mailagent_agent_llm_latency_seconds_bucket{"));

        assertThat(inboxFlags()).as("nothing deleted, nothing marked as read").singleElement()
                .satisfies(flags -> assertThat(flags.contains(Flags.Flag.SEEN)).isFalse());
    }

    @Test
    void onlyHealthAndPrometheusAreExposed() {
        assertThat(mvc.get().uri("/actuator/health")).hasStatus(HttpStatus.OK);
        assertThat(mvc.get().uri("/actuator/health")).bodyText().doesNotContain("components", "details");
        for (String hidden : List.of("metrics", "env", "beans", "configprops", "loggers", "heapdump", "info")) {
            assertThat(mvc.get().uri("/actuator/" + hidden)).as(hidden).hasStatus(HttpStatus.NOT_FOUND);
        }
        assertThat(mvc.get().uri("/actuator")).bodyText()
                .contains("/actuator/health", "/actuator/prometheus")
                .doesNotContain("/actuator/metrics", "/actuator/env");
    }

    private static MimeMessage message() throws MessagingException {
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        message.setFrom(new InternetAddress(SENDER));
        message.setRecipient(Message.RecipientType.TO, new InternetAddress(ADDRESS));
        message.setSubject(SUBJECT);
        message.setText("Invented body", "utf-8");
        message.saveChanges();
        return message;
    }

    /** The flags of every INBOX message, read through an independent read-only connection. */
    private static List<Flags> inboxFlags() throws MessagingException {
        try (Store store = GREEN_MAIL.getImap().createStore()) {
            store.connect(LOGIN, PASSWORD);
            Folder inbox = store.getFolder("INBOX");
            inbox.open(Folder.READ_ONLY);
            List<Flags> flags = new ArrayList<>();
            for (Message message : inbox.getMessages()) {
                flags.add(new Flags(message.getFlags()));
            }
            inbox.close(false);
            return flags;
        }
    }
}
