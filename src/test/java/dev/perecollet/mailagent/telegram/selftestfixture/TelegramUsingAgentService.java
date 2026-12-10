package dev.perecollet.mailagent.telegram.selftestfixture;

import dev.perecollet.mailagent.agent.application.service.AgentService;

/**
 * Violates: the telegram context calls the agent's service instead of its inbound port (AskAgent). Lives in the real
 * "telegram" package because the context rule is keyed on it; production scans exclude test classes.
 */
public class TelegramUsingAgentService {
    AgentService agent;
}
