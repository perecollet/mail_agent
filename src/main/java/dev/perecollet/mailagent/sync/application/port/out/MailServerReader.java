package dev.perecollet.mailagent.sync.application.port.out;

import dev.perecollet.mailagent.sync.domain.MailAccount;

/**
 * Opens read-only sessions on an IMAP server.
 *
 * <p><strong>Read-only contract.</strong> Implementations open folders with {@code READ_ONLY} (IMAP
 * {@code EXAMINE}) and fetch bodies with {@code BODY.PEEK}, so reading never sets {@code \Seen}. They never send,
 * move, copy, append, flag, expunge or delete mail, and never open a folder for writing.
 */
public interface MailServerReader {

    /**
     * Connects and authenticates to the account's server. The caller closes the returned session.
     *
     * @throws MailServerException if the server cannot be reached or rejects the credentials
     */
    MailboxSession open(MailAccount account);
}
