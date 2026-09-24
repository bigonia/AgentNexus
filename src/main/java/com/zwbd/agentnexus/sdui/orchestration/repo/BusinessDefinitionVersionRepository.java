package com.zwbd.agentnexus.sdui.orchestration.repo;

import com.zwbd.agentnexus.sdui.orchestration.entity.BusinessDefinitionVersionEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 业务定义版本快照仓库。部署记录按 {@code (businessId, version)} 在这里取回"当时那一版"。
 */
public interface BusinessDefinitionVersionRepository
        extends JpaRepository<BusinessDefinitionVersionEntity, String> {

    Optional<BusinessDefinitionVersionEntity> findByBusinessIdAndVersion(String businessId, Integer version);

    List<BusinessDefinitionVersionEntity> findByBusinessIdOrderByVersionDesc(String businessId);
}
