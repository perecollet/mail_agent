package dev.perecollet.mailagent.agent.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.perecollet.mailagent.agent.application.port.out.RunRepository;
import dev.perecollet.mailagent.agent.domain.Spending;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class SpendingServiceTest {

    private static final ZoneId MADRID = ZoneId.of("Europe/Madrid");
    // 00:30 in Madrid on 15 March: still 14 March in UTC, so the zone decides which day "today" is.
    private static final Instant NOW = Instant.parse("2026-03-14T23:30:00Z");
    private static final Instant START_OF_DAY = Instant.parse("2026-03-14T23:00:00Z");
    private static final Instant START_OF_MONTH = Instant.parse("2026-02-28T23:00:00Z");

    private final RunRepository runs = mock(RunRepository.class);
    private final SpendingService service =
            new SpendingService(runs, new BigDecimal("1.00"), Clock.fixed(NOW, MADRID));

    @Test
    void sumsTodayAndThisMonthFromLocalMidnight() {
        when(runs.costSince(START_OF_DAY)).thenReturn(new BigDecimal("0.0123"));
        when(runs.costSince(START_OF_MONTH)).thenReturn(new BigDecimal("2.5"));

        Spending spending = service.spending();

        assertThat(spending).isEqualTo(
                new Spending(new BigDecimal("0.0123"), new BigDecimal("2.5"), new BigDecimal("1.00")));
    }

    @Test
    void keepsTheMonthAtLeastAsHighAsTodayWhenARunFinishesBetweenTheReads() {
        when(runs.costSince(START_OF_DAY)).thenReturn(new BigDecimal("0.20"));
        when(runs.costSince(START_OF_MONTH)).thenReturn(new BigDecimal("0.10"));

        assertThat(service.spending().thisMonth()).isEqualByComparingTo("0.20");
    }
}
