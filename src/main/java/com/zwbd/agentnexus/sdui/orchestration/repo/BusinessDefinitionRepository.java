package com.zwbd.agentnexus.sdui.orchestration.repo;

import com.zwbd.agentnexus.sdui.orchestration.entity.BusinessDefinitionEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 业务定义仓库。租户过滤由 Hibernate {@code @TenantId} 自动完成，不在这里手写。
 */
public interface BusinessDefinitionRepository extends JpaRepository<BusinessDefinitionEntity, String> {

    Optional<BusinessDefinitionEntity> findByName(String name);

    List<BusinessDefinitionEntity> findByStatusOrderByUpdatedAtDesc(String status);

    boolean existsByNameAndIdNot(String name, String id);
}
