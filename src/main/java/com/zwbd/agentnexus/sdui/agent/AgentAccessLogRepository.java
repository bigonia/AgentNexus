package com.zwbd.agentnexus.sdui.agent;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AgentAccessLogRepository extends JpaRepository<AgentAccessLogEntity, String> {

    List<AgentAccessLogEntity> findByUserIdOrderByCreatedAtDesc(String userId, Pageable pageable);
}
