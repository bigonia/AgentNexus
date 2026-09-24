package com.zwbd.agentnexus.sdui.orchestration.repo;

import com.zwbd.agentnexus.sdui.orchestration.entity.ScreenOwnershipEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ScreenOwnershipRepository extends JpaRepository<ScreenOwnershipEntity, String> {
}
