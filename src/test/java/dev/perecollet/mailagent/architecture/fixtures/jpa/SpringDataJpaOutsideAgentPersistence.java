package dev.perecollet.mailagent.architecture.fixtures.jpa;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Violates JPA_ONLY_IN_AGENT_PERSISTENCE: Spring Data JPA outside agent.adapter.out.persistence. A class holding a
 * repository rather than a repository interface, so Spring Data's repository scan in the JPA tests ignores it.
 */
public class SpringDataJpaOutsideAgentPersistence {

    private JpaRepository<?, ?> repository;
}
