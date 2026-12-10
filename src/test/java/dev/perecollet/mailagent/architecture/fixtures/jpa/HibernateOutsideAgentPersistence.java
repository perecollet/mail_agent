package dev.perecollet.mailagent.architecture.fixtures.jpa;

import org.hibernate.Session;

/** Violates JPA_ONLY_IN_AGENT_PERSISTENCE: Hibernate outside agent.adapter.out.persistence. */
public class HibernateOutsideAgentPersistence {

    private Session session;
}
