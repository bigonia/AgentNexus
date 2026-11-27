package com.zwbd.agentnexus.sdui.orchestration.repo;

import com.zwbd.agentnexus.sdui.orchestration.entity.BusinessDefinitionEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;

import java.util.List;
import java.util.Optional;

/**
 * 业务定义仓库。租户过滤由 Hibernate {@code @TenantId} 自动完成，不在这里手写。
 */
public interface BusinessDefinitionRepository extends JpaRepository<BusinessDefinitionEntity, String> {
    /** Use a tenant-qualified query even for direct ID reads (EntityManager.find bypasses query filters). */
    @Override
    @Query("select definition from BusinessDefinitionEntity definition where definition.id = :id "
            + "and definition.userId = :#{T(com.zwbd.agentnexus.common.web.GlobalContext).getUserId()}")
    Optional<BusinessDefinitionEntity> findById(@Param("id") String id);


    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select definition from BusinessDefinitionEntity definition where definition.id = :businessId")
    Optional<BusinessDefinitionEntity> findByIdForUpdate(@Param("businessId") String businessId);

    Optional<BusinessDefinitionEntity> findByName(String name);

    List<BusinessDefinitionEntity> findByStatusOrderByUpdatedAtDesc(String status);

    boolean existsByNameAndIdNot(String name, String id);
}
