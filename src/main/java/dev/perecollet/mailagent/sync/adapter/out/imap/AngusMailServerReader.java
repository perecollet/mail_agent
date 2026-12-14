package dev.perecollet.mailagent.sync.adapter.out.imap;

import dev.perecollet.mailagent.sync.application.port.out.MailServerException;
import dev.perecollet.mailagent.sync.application.port.out.MailServerReader;
import dev.perecollet.mailagent.sync.application.port.out.MailboxSession;
import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.SyncFailureReason;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Store;
import java.util.Locale;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Opens read-only IMAP sessions with Eclipse Angus Mail. Gmail accounts use the {@code gimaps} store, which exposes
 * Gmail labels ({@code \Important}); every other account uses {@code imaps}, or plain {@code imap} with STARTTLS required.
 *
 * <p>Bodies are always fetched with {@code BODY.PEEK} ({@code peek=true}) and folders are only opened
 * {@code READ_ONLY} by {@link AngusMailboxSession}.
 */
@Component
public class AngusMailServerReader implements MailServerReader {

    private static final Set<String> GMAIL_HOSTS = Set.of("imap.gmail.com", "imap.googlemail.com");

    private final MimeParser mimeParser;
    private final ImapSettings settings;

    public AngusMailServerReader(MimeParser mimeParser, ImapSettings settings) {
        this.mimeParser = Objects.requireNonNull(mimeParser, "mimeParser");
        this.settings = Objects.requireNonNull(settings, "settings");
    }

    @Override
    public MailboxSession open(MailAccount account) {
        Objects.requireNonNull(account, "account");
        String protocol = protocol(account);
        Store store = null;
        try {
            Session session = Session.getInstance(properties(account, protocol));
            store = session.getStore(protocol);
            store.connect(account.host(), account.port(), account.username(), account.password());
            return new AngusMailboxSession(account.id(), store, mimeParser);
        } catch (MessagingException | RuntimeException e) {
            closeQuietly(store);
            // Account id and host only: never the username or the password.
            // Any MessagingException while connecting is a connection problem unless its chain says otherwise.
            SyncFailureReason reason = ImapFailure.classify(
                    e, e instanceof MessagingException ? SyncFailureReason.CONNECTION : SyncFailureReason.OTHER);
            if (reason == SyncFailureReason.AUTH) {
                // The server's reply is copied into the exception and often echoes the login (an email address),
                // so the cause is dropped: it would reach the logs through the stack trace.
                throw new MailServerException("Authentication failed for the IMAP account %s (%s): %s"
                        .formatted(account.id(), account.host(), AuthenticationFailedException.class.getSimpleName()),
                        reason);
            }
            // No cause either: a greeting, BYE or NO reply may echo the login or other server text (ImapFailure).
            throw new MailServerException("Cannot connect to the IMAP server of account %s (%s): %s"
                    .formatted(account.id(), account.host(), ImapFailure.describe(e)), reason);
        }
    }

    /** {@code gimaps} for Gmail, so that labels are available; otherwise {@code imaps} or plain {@code imap}. */
    static String protocol(MailAccount account) {
        if (GMAIL_HOSTS.contains(account.host().toLowerCase(Locale.ROOT))) {
            return "gimaps";
        }
        return account.ssl() ? "imaps" : "imap";
    }

    /** Per-account session properties under the prefix of the protocol actually used. Never sets mail.debug. */
    Properties properties(MailAccount account, String protocol) {
        String prefix = "mail." + protocol + ".";
        String timeout = settings.timeoutMillis();
        Properties properties = new Properties();
        properties.setProperty(prefix + "host", account.host());
        properties.setProperty(prefix + "port", Integer.toString(account.port()));
        properties.setProperty(prefix + "peek", "true");
        properties.setProperty(prefix + "connectiontimeout", timeout);
        properties.setProperty(prefix + "timeout", timeout);
        properties.setProperty(prefix + "writetimeout", timeout);
        properties.setProperty(prefix + "throwsearchexception", "true");
        if (!protocol.equals("imap")) {
            properties.setProperty(prefix + "ssl.checkserveridentity", "true");
        } else if (settings.requireStartTls()) {
            // Without these, a server that does not offer STARTTLS (or a stripped capability) would get the
            // password and the mail in cleartext.
            properties.setProperty(prefix + "starttls.enable", "true");
            properties.setProperty(prefix + "starttls.required", "true");
            properties.setProperty(prefix + "ssl.checkserveridentity", "true");
        }
        return properties;
    }

    private static void closeQuietly(Store store) {
        if (store == null) {
            return;
        }
        try {
            store.close();
        } catch (MessagingException | RuntimeException ignored) {
            // the connection failed anyway; the original error is reported
        }
    }
}
