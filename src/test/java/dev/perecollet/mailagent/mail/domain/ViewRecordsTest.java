package dev.perecollet.mailagent.mail.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ViewRecordsTest {

    private static final OffsetDateTime DATE = OffsetDateTime.of(2026, 3, 15, 10, 0, 0, 0, ZoneOffset.UTC);

    private static EmailSummary summary(List<String> recipients) {
        return new EmailSummary(1, DATE, "main", Direction.INBOUND, "friend@friend.example", recipients,
                "Subject", false, false, "snippet");
    }

    private static EmailDetail detail(String body) {
        return new EmailDetail(1, DATE, "main", Direction.INBOUND, "friend@friend.example",
                List.of("me@mine.example"), List.of(), "Subject", false, body, false, List.of());
    }

    @Test
    void summaryAcceptsUpToThreeRecipientsAndRejectsMore() {
        assertThat(summary(List.of("a@one.example", "b@one.example", "c@one.example")).recipients()).hasSize(3);
        assertThatThrownBy(() -> summary(List.of("a@one.example", "b@one.example", "c@one.example", "d@one.example")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void detailAcceptsAFullBodyAndRejectsALongerOne() {
        assertThat(detail("x".repeat(EmailDetail.MAX_BODY_CHARS)).bodyStripped()).hasSize(4000);
        assertThatThrownBy(() -> detail("x".repeat(EmailDetail.MAX_BODY_CHARS + 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void threadAcceptsTwentyMessagesAndRejectsMore() {
        assertThat(new ThreadView(messages(20), false).messages()).hasSize(20);
        assertThatThrownBy(() -> new ThreadView(messages(21), true)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void threadRejectsDetails() {
        assertThatThrownBy(() -> new ThreadView(List.of(detail("body")), false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unansweredItemRejectsDetailsAndNegativeDays() {
        assertThatThrownBy(() -> new UnansweredItem(detail("body"), 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new UnansweredItem(summary(List.of()), -1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new UnansweredItem(new ProtectedEmail(1, DATE, "main"), 0).daysWaiting()).isZero();
    }

    @Test
    void listsAreDefensivelyCopied() {
        List<String> recipients = new ArrayList<>(List.of("a@one.example"));
        EmailSummary summary = summary(recipients);

        recipients.add("b@one.example");

        assertThat(summary.recipients()).containsExactly("a@one.example");
    }

    private static List<EmailView> messages(int count) {
        List<EmailView> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(new ProtectedEmail(i, DATE, "main"));
        }
        return list;
    }
}
