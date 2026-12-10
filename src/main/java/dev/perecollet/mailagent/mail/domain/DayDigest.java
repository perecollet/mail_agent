package dev.perecollet.mailagent.mail.domain;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * Compact material for the model to summarize one day (design §7, {@code get_day_digest}).
 *
 * @param important       important emails (design D7), summaries only, at most the requested number
 * @param others          the remaining received emails grouped by sender, most frequent first
 * @param protectedEmails protected emails, listed by id only: never grouped by sender nor marked important
 */
public record DayDigest(
        LocalDate date,
        Totals totals,
        List<EmailView> important,
        List<SenderGroup> others,
        List<ProtectedEmail> protectedEmails) {

    public DayDigest {
        Objects.requireNonNull(date, "date");
        Objects.requireNonNull(totals, "totals");
        important = List.copyOf(important);
        others = List.copyOf(others);
        protectedEmails = List.copyOf(protectedEmails);
    }

    /**
     * Counts over every email of the day, protected ones included.
     *
     * @param important      every important email, also those beyond the requested number
     * @param protectedCount protected emails, also counted in {@code received} or {@code sent}
     */
    public record Totals(int received, int sent, int important, int protectedCount) {

        public Totals {
            if (received < 0 || sent < 0 || important < 0 || protectedCount < 0) {
                throw new IllegalArgumentException("totals must not be negative");
            }
        }
    }

    /** Received emails of one sender that were not important. */
    public record SenderGroup(String sender, int count) {

        public SenderGroup {
            Objects.requireNonNull(sender, "sender");
            if (count < 1) {
                throw new IllegalArgumentException("count must be positive");
            }
        }
    }
}
