package dev.perecollet.mailagent.sync.adapter.out.imap;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.mail.MessagingException;
import org.eclipse.angus.mail.iap.CommandFailedException;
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
}
