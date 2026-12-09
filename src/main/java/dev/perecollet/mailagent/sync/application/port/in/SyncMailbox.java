package dev.perecollet.mailagent.sync.application.port.in;

import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.SyncRunResult;
import java.util.List;

/**
 * Incremental sync of an account: indexes the messages that arrived since the last pass and refreshes the read
 * status of recent emails.
 */
public interface SyncMailbox {

    /**
     * Synchronizes every configured folder of the account over one read-only session. A folder that fails is
     * recorded as a failed run and does not stop the others. After a successful incremental pass, the folder's
     * flags are refreshed as a separate {@code FLAGS} run.
     *
     * @return per folder that could be registered, in folder order: its {@code INCREMENTAL} result, followed by a
     *         {@code FLAGS} result when the incremental pass succeeded
     * @throws dev.perecollet.mailagent.sync.application.port.out.MailServerException if the account cannot be
     *         reached or its folders cannot be listed
     */
    List<SyncRunResult> syncAccount(MailAccount account);
}
