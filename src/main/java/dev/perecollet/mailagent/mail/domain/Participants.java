package dev.perecollet.mailagent.mail.domain;

import java.util.List;
import java.util.Objects;

/**
 * Sender and recipients of one indexed email, as bare {@code local@domain} addresses (the index stores them
 * lowercase, without display names).
 *
 * @param from     sender address; may be null when the header was missing or unparseable
 * @param to       {@code To} addresses; null means none
 * @param cc       {@code Cc} addresses; null means none
 * @param outbound whether the user sent the email (direction {@code OUTBOUND})
 */
public record Participants(String from, List<String> to, List<String> cc, boolean outbound) {

    public Participants {
        to = withoutNulls(to);
        cc = withoutNulls(cc);
    }

    /** Counts only: addresses are personal data and must not reach the logs. */
    @Override
    public String toString() {
        return "Participants[from=%s, to=%d, cc=%d, outbound=%s]"
                .formatted(from == null ? "none" : "1", to.size(), cc.size(), outbound);
    }

    private static List<String> withoutNulls(List<String> addresses) {
        return addresses == null ? List.of() : addresses.stream().filter(Objects::nonNull).toList();
    }
}
