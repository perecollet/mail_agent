package dev.perecollet.mailagent.sync.adapter.out.imap;

import java.time.Duration;

/**
 * Exposes {@link ImapSettings#withoutStartTlsForTestsOnly(Duration)} to integration tests outside this package that
 * talk to GreenMail's plain IMAP server. Lives in test sources only, so production code still cannot reach it.
 */
public final class GreenMailImapSettings {

    private GreenMailImapSettings() {}

    /** Settings that allow plain {@code imap} without STARTTLS, with a short timeout for tests. */
    public static ImapSettings withoutStartTls() {
        return ImapSettings.withoutStartTlsForTestsOnly(Duration.ofSeconds(10));
    }
}
