package dev.perecollet.mailagent.mail.domain;

import java.util.Objects;

/**
 * Non-AI importance heuristic, computed at query time (design D7). The first matching rule wins:
 *
 * <ol>
 *   <li>sent by the user → not important;</li>
 *   <li>has {@code List-Unsubscribe} and the sender is not a known correspondent → not important
 *       (bulk mail, even if the provider flagged it);</li>
 *   <li>flagged important by the provider → important;</li>
 *   <li>from a known correspondent and addressed directly to the user → important;</li>
 *   <li>otherwise → not important.</li>
 * </ol>
 *
 * Stateless and thread-safe.
 */
public final class ImportancePolicy {

    public boolean isImportant(ImportanceSignals signals) {
        Objects.requireNonNull(signals, "signals");
        if (signals.outbound()) {
            return false;
        }
        if (signals.hasListUnsubscribe() && !signals.knownCorrespondent()) {
            return false;
        }
        if (signals.providerImportant()) {
            return true;
        }
        return signals.knownCorrespondent() && signals.directRecipient();
    }
}
