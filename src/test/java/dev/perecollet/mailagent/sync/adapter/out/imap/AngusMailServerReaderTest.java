package dev.perecollet.mailagent.sync.adapter.out.imap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import dev.perecollet.mailagent.sync.application.port.out.MailServerException;
import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.SyncFailureReason;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class AngusMailServerReaderTest {

    @ParameterizedTest
    @CsvSource({
        "imap.gmail.com, true, gimaps",
        "IMAP.Gmail.com, true, gimaps",
        "imap.example.com, true, imaps",
        "imap.example.com, false, imap"
    })
    void choosesTheProtocolFromHostAndSsl(String host, boolean ssl, String protocol) {
        MailAccount account = new MailAccount(
                "test", host, 993, ssl, "me@example.com", "invented-password",
                List.of("me@example.com"), List.of("INBOX"));

        assertThat(AngusMailServerReader.protocol(account)).isEqualTo(protocol);
    }

    @ParameterizedTest
    @ValueSource(strings = {"imap", "imaps", "gimaps"})
    void alwaysPeeksAndBoundsEveryNetworkOperation(String protocol) {
        AngusMailServerReader reader =
                new AngusMailServerReader(mock(MimeParser.class), new ImapSettings(Duration.ofSeconds(7)));
        MailAccount account = new MailAccount(
                "test", "imap.example.com", 993, true, "me@example.com", "invented-password",
                List.of("me@example.com"), List.of("INBOX"));

        Properties properties = reader.properties(account, protocol);

        String prefix = "mail." + protocol + ".";
        assertThat(properties)
                .containsEntry(prefix + "peek", "true")
                .containsEntry(prefix + "connectiontimeout", "7000")
                .containsEntry(prefix + "timeout", "7000")
                .containsEntry(prefix + "writetimeout", "7000");
        assertThat(properties).containsEntry(prefix + "ssl.checkserveridentity", "true");
        // mail.debug and mail.debug.auth* would print the IMAP dialogue, credentials included
        assertThat(properties.stringPropertyNames()).noneMatch(name -> name.contains("debug"));
    }

    @Test
    void requiresStartTlsOnPlainImap() {
        AngusMailServerReader reader =
                new AngusMailServerReader(mock(MimeParser.class), new ImapSettings(Duration.ofSeconds(7)));

        Properties properties = reader.properties(plainAccount(), "imap");

        assertThat(properties)
                .containsEntry("mail.imap.starttls.enable", "true")
                .containsEntry("mail.imap.starttls.required", "true")
                .containsEntry("mail.imap.ssl.checkserveridentity", "true");
    }

    @ParameterizedTest
    @ValueSource(strings = {"imaps", "gimaps"})
    void doesNotSetStartTlsOnImplicitTls(String protocol) {
        AngusMailServerReader reader =
                new AngusMailServerReader(mock(MimeParser.class), new ImapSettings(Duration.ofSeconds(7)));

        Properties properties = reader.properties(plainAccount(), protocol);

        assertThat(properties.stringPropertyNames()).noneMatch(name -> name.contains("starttls"));
    }

    @Test
    void testOnlySettingsAllowPlainImapWithoutStartTls() {
        AngusMailServerReader reader = new AngusMailServerReader(
                mock(MimeParser.class), ImapSettings.withoutStartTlsForTestsOnly(Duration.ofSeconds(7)));

        Properties properties = reader.properties(plainAccount(), "imap");

        assertThat(properties.stringPropertyNames())
                .noneMatch(name -> name.contains("starttls") || name.contains("ssl"));
    }

    @Test
    void aRefusedConnectionIsAConnectionFailure() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        AngusMailServerReader reader = new AngusMailServerReader(
                mock(MimeParser.class), ImapSettings.withoutStartTlsForTestsOnly(Duration.ofSeconds(2)));
        MailAccount account = new MailAccount("test", "127.0.0.1", closedPort, false, "me@example.com",
                "invented-password", List.of("me@example.com"), List.of("INBOX"));

        assertThatThrownBy(() -> reader.open(account))
                .isInstanceOfSatisfying(MailServerException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(SyncFailureReason.CONNECTION));
    }

    private static MailAccount plainAccount() {
        return new MailAccount(
                "test", "imap.example.com", 143, false, "me@example.com", "invented-password",
                List.of("me@example.com"), List.of("INBOX"));
    }
}
