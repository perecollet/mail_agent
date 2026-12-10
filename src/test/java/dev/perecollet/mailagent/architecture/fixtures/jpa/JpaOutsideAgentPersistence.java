package dev.perecollet.mailagent.architecture.fixtures.jpa;

import jakarta.persistence.EntityManager;

/** Violates JPA_ONLY_IN_AGENT_PERSISTENCE: Jakarta Persistence outside agent.adapter.out.persistence. */
public class JpaOutsideAgentPersistence {

    private EntityManager entityManager;
}
