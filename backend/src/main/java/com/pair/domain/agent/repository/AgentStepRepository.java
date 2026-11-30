package com.pair.domain.agent.repository;

import java.util.List;

import com.pair.domain.agent.entity.AgentStep;

import org.springframework.data.jpa.repository.JpaRepository;

public interface AgentStepRepository extends JpaRepository<AgentStep, Long> {

    List<AgentStep> findByRunIdOrderByIdAsc(Long runId);
}
