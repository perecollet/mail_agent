package dev.perecollet.mailagent.sync.adapter.out.imap;

import static org.assertj.core.api.Assertions.assertThat;

import dev.perecollet.mailagent.sync.domain.SyncFailureReason;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.FolderClosedException;
import jakarta.mail.MessagingException;
import jakarta.mail.StoreClosedException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import javax.net.ssl.SSLHandshakeException;
import org.eclipse.angus.mail.iap.CommandFailedException;
import org.eclipse.angus.mail.iap.ConnectionException;
import org.eclipse.angus.mail.util.MailConnectException;
import org.eclipse.angus.mail.util.SocketConnectException;
import org.junit.jupiter.api.Test;

class ImapFailureTest {

    /** Stands for mailbox content the server may echo in an error; upper case so it looks like a response code. */
    private static final String MARKER = "SECRET-MARKER";

    @Test
    void keepsOnlyStandardResponseCodes() {
        String described = ImapFailure.describe(new MessagingException("NO [" + MARKER + "] [OVERQUOTA] full"));

        assertThat(described).isEqualTo("MessagingException [OVERQUOTA]");
    }

    @Test
    void namesTheNextExceptionChainWithoutItsMessages() {
        MessagingException failure = new MessagingException("outer " + MARKER);
        failure.setNextException(new CommandFailedException("NO [AUTHENTICATIONFAILED] " + MARKER));

        assertThat(ImapFailure.describe(failure))
                .isEqualTo("MessagingException <- CommandFailedException [AUTHENTICATIONFAILED]")
                .doesNotContain(MARKER);
    }

    @Test
    void stopsOnACycleInTheCauseChain() {
        MessagingException first = new MessagingException(MARKER);
        MessagingException second = new MessagingException(MARKER, first);
        first.setNextException(second);

        assertThat(ImapFailure.describe(first)).isEqualTo("MessagingException <- MessagingException");
    }

    @Test
    void anAnonymousExceptionIsNamedByItsFullClassName() {
        RuntimeException anonymous = new RuntimeException(MARKER) {};

        assertThat(ImapFailure.describe(anonymous)).startsWith(ImapFailureTest.class.getName()).doesNotContain(MARKER);
    }

    @Test
    void aMissingCauseIsSaidSo() {
        assertThat(ImapFailure.describe(null)).isEqualTo("no cause");
    }

    // --- classification (design §14) ---

    @Test
    void anAuthenticationFailureAnywhereInTheChainIsAuth() {
        MessagingException failure = new MessagingException("outer", new AuthenticationFailedException(MARKER));

        assertThat(ImapFailure.classify(failure, SyncFailureReason.OTHER)).isEqualTo(SyncFailureReason.AUTH);
    }

    @Test
    void authWinsOverAConnectionFailureInTheSameChain() {
        MessagingException outer = new MessagingException("x", new StoreClosedException(null, "x"));
        outer.setNextException(new AuthenticationFailedException());

        assertThat(ImapFailure.classify(outer, SyncFailureReason.OTHER)).isEqualTo(SyncFailureReason.AUTH);
    }

    @Test
    void aSocketTimeoutIsTimeoutEvenWhenWrappedInAConnectionFailure() {
        MailConnectException failure = new MailConnectException(
                new SocketConnectException("connect", new SocketTimeoutException(), "host", 993, 1000));

        assertThat(ImapFailure.classify(failure, SyncFailureReason.OTHER)).isEqualTo(SyncFailureReason.TIMEOUT);
        assertThat(ImapFailure.classify(new MessagingException("read", new SocketTimeoutException()),
                SyncFailureReason.OTHER)).isEqualTo(SyncFailureReason.TIMEOUT);
    }

    @Test
    void refusedUnknownTlsAndDroppedConnectionsAreConnection() {
        assertThat(ImapFailure.classify(new MessagingException("x", new ConnectException()), SyncFailureReason.OTHER))
                .isEqualTo(SyncFailureReason.CONNECTION);
        assertThat(ImapFailure.classify(new MessagingException("x", new UnknownHostException()),
                SyncFailureReason.OTHER)).isEqualTo(SyncFailureReason.CONNECTION);
        assertThat(ImapFailure.classify(new MessagingException("x", new SSLHandshakeException("x")),
                SyncFailureReason.OTHER)).isEqualTo(SyncFailureReason.CONNECTION);
        assertThat(ImapFailure.classify(new MessagingException("x", new ConnectionException()),
                SyncFailureReason.OTHER)).isEqualTo(SyncFailureReason.CONNECTION);
        assertThat(ImapFailure.classify(new StoreClosedException(null), SyncFailureReason.OTHER))
                .isEqualTo(SyncFailureReason.CONNECTION);
        assertThat(ImapFailure.classify(new FolderClosedException(null), SyncFailureReason.OTHER))
                .isEqualTo(SyncFailureReason.CONNECTION);
    }

    @Test
    void anythingElseIsTheFallbackWhateverItsMessageSays() {
        MessagingException failure = new MessagingException("timeout connection refused [AUTHENTICATIONFAILED]");

        assertThat(ImapFailure.classify(failure, SyncFailureReason.OTHER)).isEqualTo(SyncFailureReason.OTHER);
        assertThat(ImapFailure.classify(failure, SyncFailureReason.CONNECTION))
                .isEqualTo(SyncFailureReason.CONNECTION);
        assertThat(ImapFailure.classify(null, SyncFailureReason.OTHER)).isEqualTo(SyncFailureReason.OTHER);
    }

    @Test
    void classificationStopsOnACycle() {
        MessagingException first = new MessagingException(MARKER);
        MessagingException second = new MessagingException(MARKER, first);
        first.setNextException(second);

        assertThat(ImapFailure.classify(first, SyncFailureReason.OTHER)).isEqualTo(SyncFailureReason.OTHER);
    }
}
