package dev.perecollet.mailagent.agent.adapter.out.persistence;

import jakarta.persistence.EntityManager;

/**
 * Compliant fixture of {@code ArchitectureRulesSelfTest}: JPA inside agent.adapter.out.persistence. Not an
 * {@code @Entity}, so the JPA tests' entity scan ignores it.
 */
class JpaInAgentPersistenceFixture {

    private EntityManager entityManager;
}
