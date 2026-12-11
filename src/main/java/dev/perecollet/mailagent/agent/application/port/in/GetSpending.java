package dev.perecollet.mailagent.agent.application.port.in;

import dev.perecollet.mailagent.agent.domain.Spending;

/** Reports what the Claude API has cost today and this month ({@code /coste}). */
public interface GetSpending {

    Spending spending();
}
