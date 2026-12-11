package dev.perecollet.mailagent.agent.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class TurnTest {

    private static final Instant AT = Instant.parse("2026-12-10T09:00:00Z");

    @Test
    void factoriesSetTheRole() {
        assertThat(Turn.user("Any invoice today?", AT).role()).isEqualTo(Turn.Role.USER);
        assertThat(Turn.assistant("No invoices today.", AT).role()).isEqualTo(Turn.Role.ASSISTANT);
    }

    @Test
    void rejectsBlankContent() {
        assertThatIllegalArgumentException().isThrownBy(() -> Turn.user("  ", AT));
    }

    @Test
    void rejectsNulCharacters() {
        assertThatIllegalArgumentException().isThrownBy(() -> Turn.user("a\0b", AT));
    }
}
