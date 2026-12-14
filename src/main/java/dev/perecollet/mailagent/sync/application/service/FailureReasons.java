package dev.perecollet.mailagent.sync.application.service;

import dev.perecollet.mailagent.sync.application.port.out.MailServerException;
import dev.perecollet.mailagent.sync.domain.SyncFailureReason;

/** Reason to count a failure under: as classified by the mail adapter, or {@code OTHER} for anything else. */
final class FailureReasons {

    private FailureReasons() {
    }

    static SyncFailureReason of(RuntimeException failure) {
        return failure instanceof MailServerException mailServer ? mailServer.reason() : SyncFailureReason.OTHER;
    }
}
