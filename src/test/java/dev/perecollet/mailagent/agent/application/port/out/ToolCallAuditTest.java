package dev.perecollet.mailagent.agent.application.port.out;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ToolCallAuditTest {

    private static final UUID RUN = UUID.randomUUID();
    private static final Instant AT = Instant.parse("2026-03-01T09:00:00Z");

    private static ToolCallAudit audit(int iteration, String tool, String input, Integer items, Integer chars,
            Duration duration, String error) {
        return new ToolCallAudit(RUN, iteration, tool, input, items, chars, duration, error, AT);
    }

    @Test
    void successfulAndFailedCallsAreAccepted() {
        assertThat(audit(1, "search_emails", "{}", 3, 120, Duration.ofMillis(5), null).failed()).isFalse();
        assertThat(audit(2, "get_email", "{}", null, null, Duration.ZERO, "Invalid arguments").failed()).isTrue();
    }

    @Test
    void invalidValuesAreRejected() {
        Duration ms = Duration.ofMillis(1);
        Duration negative = Duration.ofMillis(-1);
        assertThatThrownBy(() -> audit(0, "t", "{}", 0, 0, ms, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> audit(1, " ", "{}", 0, 0, ms, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> audit(1, "t", " ", 0, 0, ms, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> audit(1, "t", "{}", -1, 0, ms, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> audit(1, "t", "{}", 0, -1, ms, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> audit(1, "t", "{}", 0, 0, negative, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> audit(1, "t", "{}", 0, 0, ms, " ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> audit(1, "t", "{}", 0, 0, null, null)).isInstanceOf(NullPointerException.class);
    }
}
