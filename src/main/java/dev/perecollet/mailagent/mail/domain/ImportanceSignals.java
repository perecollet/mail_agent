package dev.perecollet.mailagent.mail.domain;

/**
 * What the index knows about one email for the importance heuristic (design D7).
 *
 * @param outbound            the user sent it
 * @param providerImportant   the provider marked it important (Gmail {@code \Important})
 * @param hasListUnsubscribe  it carries a {@code List-Unsubscribe} header (newsletter, mailing list)
 * @param directRecipient     one of the user's addresses is in {@code To} (not only {@code Cc}/{@code Bcc})
 * @param knownCorrespondent  the user has written to the sender before
 */
public record ImportanceSignals(
        boolean outbound,
        boolean providerImportant,
        boolean hasListUnsubscribe,
        boolean directRecipient,
        boolean knownCorrespondent) {
}
