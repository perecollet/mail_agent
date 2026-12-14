package dev.perecollet.mailagent.agent.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class SpendingTest {

    private static final BigDecimal BUDGET = new BigDecimal("1.00");

    @Test
    void theBudgetIsExhaustedOnceTodayReachesIt() {
        assertThat(new Spending(new BigDecimal("0.99"), BigDecimal.ONE, BUDGET).budgetExhausted()).isFalse();
        assertThat(new Spending(new BigDecimal("1.0"), BigDecimal.TEN, BUDGET).budgetExhausted()).isTrue();
    }

    @Test
    void remainingTodayIsTheBudgetMinusTodayAndNeverNegative() {
        assertThat(new Spending(new BigDecimal("0.25"), BigDecimal.ONE, BUDGET).remainingToday())
                .isEqualByComparingTo("0.75");
        assertThat(new Spending(BigDecimal.ZERO, BigDecimal.ZERO, BUDGET).remainingToday())
                .isEqualByComparingTo(BUDGET);
        assertThat(new Spending(new BigDecimal("1.20"), new BigDecimal("2"), BUDGET).remainingToday())
                .as("a run may overshoot the budget it started under").isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void rejectsNegativeAmounts() {
        BigDecimal negative = new BigDecimal("-0.01");

        assertThatThrownBy(() -> new Spending(negative, BigDecimal.ONE, BUDGET))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Spending(BigDecimal.ZERO, BigDecimal.ONE, negative))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsAMonthBelowToday() {
        BigDecimal today = BigDecimal.ONE;
        BigDecimal month = new BigDecimal("0.5");

        assertThatThrownBy(() -> new Spending(today, month, BUDGET)).isInstanceOf(IllegalArgumentException.class);
    }
}
