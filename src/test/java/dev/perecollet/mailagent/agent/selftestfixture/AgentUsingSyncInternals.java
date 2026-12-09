package dev.perecollet.mailagent.agent.selftestfixture;

import dev.perecollet.mailagent.sync.application.service.SyncSettings;

/**
 * Violates: the agent context reaches into the internals of sync. Lives in the real "agent" package because the
 * context rule is keyed on it; production scans exclude test classes.
 */
public class AgentUsingSyncInternals {
    SyncSettings settings;
}
