package dev.perecollet.mailagent.agent.selftestfixture;

import dev.perecollet.mailagent.mail.application.port.in.ViewEmail;

/**
 * Violates: the agent uses the owner-only {@code ViewEmail} port, which does not redact protected emails. Lives in
 * the real "agent" package because the rule is keyed on it; production scans exclude test classes.
 */
public class AgentUsingViewEmail {
    ViewEmail viewEmail;
}
