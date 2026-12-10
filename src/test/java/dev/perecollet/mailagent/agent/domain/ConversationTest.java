package dev.perecollet.mailagent.agent.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class ConversationTest {

    private static final Instant START = Instant.parse("2026-12-10T09:00:00Z");

    private final Conversation open = new Conversation(1L, 123456789L, START, null);

    @Test
    void closingReturnsAClosedCopy() {
        Conversation closed = open.close(START.plusSeconds(60));

        assertThat(closed.isOpen()).isFalse();
        assertThat(closed.closedAt()).isEqualTo(START.plusSeconds(60));
        assertThat(open.isOpen()).isTrue();
    }

    @Test
    void cannotCloseTwice() {
        Conversation closed = open.close(START);

        assertThatIllegalStateException().isThrownBy(() -> closed.close(START));
    }

    @Test
    void rejectsClosingBeforeStarting() {
        assertThatIllegalArgumentException().isThrownBy(() -> open.close(START.minusSeconds(1)));
    }

    @Test
    void rejectsANonPositiveId() {
        assertThatIllegalArgumentException().isThrownBy(() -> new Conversation(0L, 1L, START, null));
    }
}
