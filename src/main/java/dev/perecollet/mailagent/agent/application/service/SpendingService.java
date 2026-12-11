package dev.perecollet.mailagent.agent.application.service;

import dev.perecollet.mailagent.agent.application.port.in.GetSpending;
import dev.perecollet.mailagent.agent.application.port.out.RunRepository;
import dev.perecollet.mailagent.agent.domain.Spending;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;

/**
 * Today's and this month's API spend, from the stored runs. Days and months start at local midnight in the clock's
 * zone, as the daily budget of {@link AgentService} does.
 */
public class SpendingService implements GetSpending {

    private final RunRepository runs;
    private final BigDecimal dailyBudgetUsd;
    private final Clock clock;

    public SpendingService(RunRepository runs, BigDecimal dailyBudgetUsd, Clock clock) {
        this.runs = Objects.requireNonNull(runs, "runs");
        this.dailyBudgetUsd = Objects.requireNonNull(dailyBudgetUsd, "dailyBudgetUsd");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Spending spending() {
        ZoneId zone = clock.getZone();
        LocalDate today = LocalDate.now(clock);
        BigDecimal spentToday = runs.costSince(today.atStartOfDay(zone).toInstant());
        BigDecimal spentThisMonth = runs.costSince(today.withDayOfMonth(1).atStartOfDay(zone).toInstant());
        // Costs only grow and today is read first, so the month is never below today; max() is only a safeguard.
        return new Spending(spentToday, spentThisMonth.max(spentToday), dailyBudgetUsd);
    }
}
