package dev.perecollet.mailagent.sync.application.port.in;

import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.SyncRunResult;
import java.util.List;

/** Incremental sync of an account: indexes the messages that arrived since the last pass. */
public interface SyncMailbox {

    /**
     * Synchronizes every configured folder of the account over one read-only connection. A folder that fails
     * is recorded as a failed run and does not stop the others.
     *
     * @return one result per folder that could be registered, in folder order
     * @throws dev.perecollet.mailagent.sync.application.port.out.MailServerException if the account cannot be
     *         reached or its folders cannot be listed
     */
    List<SyncRunResult> syncAccount(MailAccount account);
}
