package dev.perecollet.mailagent.agent.domain;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * What the Claude API has cost, as recorded in {@code agent_run}: today's and this month's spend (in the
 * application's time zone) and the daily budget they are measured against. All amounts in USD.
 */
public record Spending(BigDecimal today, BigDecimal thisMonth, BigDecimal dailyBudget) {

    public Spending {
        requireNonNegative(today, "today");
        requireNonNegative(thisMonth, "thisMonth");
        requireNonNegative(dailyBudget, "dailyBudget");
        if (thisMonth.compareTo(today) < 0) {
            throw new IllegalArgumentException("thisMonth must include today: " + thisMonth + " < " + today);
        }
    }

    /** Whether today's spend reached the budget, so the agent makes no more API calls today. */
    public boolean budgetExhausted() {
        return today.compareTo(dailyBudget) >= 0;
    }

    /** What is left of today's budget; never negative, since a run can overshoot the budget it started under. */
    public BigDecimal remainingToday() {
        return dailyBudget.subtract(today).max(BigDecimal.ZERO);
    }

    private static void requireNonNegative(BigDecimal amount, String name) {
        Objects.requireNonNull(amount, name);
        if (amount.signum() < 0) {
            throw new IllegalArgumentException(name + " must not be negative: " + amount);
        }
    }
}
