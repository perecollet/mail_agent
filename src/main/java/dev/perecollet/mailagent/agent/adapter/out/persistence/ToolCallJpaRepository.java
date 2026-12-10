package dev.perecollet.mailagent.agent.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

interface ToolCallJpaRepository extends JpaRepository<ToolCallEntity, Long> {
}
