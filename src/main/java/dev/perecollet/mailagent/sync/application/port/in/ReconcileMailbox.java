package dev.perecollet.mailagent.sync.application.port.in;

import dev.perecollet.mailagent.sync.domain.MailAccount;
import dev.perecollet.mailagent.sync.domain.SyncRunResult;
import java.util.List;

/** Daily reconciliation of an account: marks as deleted the stored emails no longer on the server (design §5.4). */
public interface ReconcileMailbox {

    /**
     * Reconciles every configured folder of the account over one read-only session. A folder that fails is recorded
     * as a failed {@code RECONCILE} run and does not stop the others. Folders never synchronized, or whose
     * UIDVALIDITY changed, are skipped without a run.
     *
     * @return one {@code RECONCILE} result per reconciled folder, in folder order
     * @throws dev.perecollet.mailagent.sync.application.port.out.MailServerException if the account cannot be
     *         reached or its folders cannot be listed
     */
    List<SyncRunResult> reconcileAccount(MailAccount account);
}
