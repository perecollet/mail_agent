package dev.perecollet.mailagent.agent.selftestfixture;

import dev.perecollet.mailagent.sync.application.port.in.SyncMailbox;

/** Compliant: the agent context uses sync only through an inbound port. */
public class AgentUsingSyncPort {
    SyncMailbox sync;
}
