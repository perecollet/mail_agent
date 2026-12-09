package dev.perecollet.mailagent.sync.adapter.out.imap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.perecollet.mailagent.sync.domain.MailAccount;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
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
        assertThat(properties.getProperty(prefix + "ssl.checkserveridentity"))
                .isEqualTo(protocol.equals("imap") ? null : "true");
        // mail.debug and mail.debug.auth* would print the IMAP dialogue, credentials included
        assertThat(properties.stringPropertyNames()).noneMatch(name -> name.contains("debug"));
    }
}
