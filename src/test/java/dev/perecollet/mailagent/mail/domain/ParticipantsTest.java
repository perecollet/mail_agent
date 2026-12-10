package dev.perecollet.mailagent.mail.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class ParticipantsTest {

    @Test
    void toStringShowsCountsOnly() {
        Participants participants = new Participants(
                "sender@bank.example", List.of("a@example.org", "b@example.org"), List.of("c@example.org"), false);

        assertThat(participants.toString())
                .isEqualTo("Participants[from=1, to=2, cc=1, outbound=false]")
                .doesNotContain("@");
    }

    @Test
    void toStringWithoutSender() {
        assertThat(new Participants(null, null, null, true).toString())
                .isEqualTo("Participants[from=none, to=0, cc=0, outbound=true]");
    }
}
