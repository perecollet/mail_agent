package dev.perecollet.mailagent.agent.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

class TokenUsageTest {

    @Test
    void addsEachKindOfToken() {
        TokenUsage total = new TokenUsage(10, 20, 30, 40).plus(new TokenUsage(1, 2, 3, 4));

        assertThat(total).isEqualTo(new TokenUsage(11, 22, 33, 44));
    }

    @Test
    void zeroIsNeutral() {
        TokenUsage usage = new TokenUsage(1, 2, 3, 4);

        assertThat(usage.plus(TokenUsage.ZERO)).isEqualTo(usage);
    }

    @Test
    void failsOnOverflowInsteadOfWrapping() {
        TokenUsage huge = new TokenUsage(Integer.MAX_VALUE, 0, 0, 0);

        assertThatExceptionOfType(ArithmeticException.class).isThrownBy(() -> huge.plus(new TokenUsage(1, 0, 0, 0)));
    }

    @Test
    void rejectsNegativeCounts() {
        assertThatIllegalArgumentException().isThrownBy(() -> new TokenUsage(0, 0, -1, 0));
    }
}
