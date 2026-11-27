package com.zwbd.agentnexus.sdui.orchestration.repo;

import com.zwbd.agentnexus.sdui.orchestration.entity.BusinessDeploymentEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

/** 部署记录仓库，活动业务恢复依据设备绑定，不依赖是否生成交互 token。 */
public interface BusinessDeploymentRepository extends JpaRepository<BusinessDeploymentEntity, String> {

    /** Direct ID reads must remain tenant-qualified as well. */
    @Override
    @Query("select d from BusinessDeploymentEntity d where d.id = :id "
            + "and d.userId = :#{T(com.zwbd.agentnexus.common.web.GlobalContext).getUserId()}")
    java.util.Optional<BusinessDeploymentEntity> findById(@Param("id") String id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from BusinessDeploymentEntity d where d.id = :deploymentId")
    java.util.Optional<BusinessDeploymentEntity> findByIdForUpdate(@Param("deploymentId") String deploymentId);

    /** 某业务的部署历史，按部署时间倒序。带 {@link Pageable} 是为了把"最近 N 条"交给数据库截断。 */
    List<BusinessDeploymentEntity> findByBusinessIdOrderByDeployedAtDesc(String businessId,
                                                                        Pageable pageable);

    Page<BusinessDeploymentEntity> findPageByBusinessIdOrderByDeployedAtDesc(String businessId,
                                                                              Pageable pageable);

    List<BusinessDeploymentEntity> findByBusinessIdOrderByDeployedAtDesc(String businessId);

    List<BusinessDeploymentEntity> findByBusinessIdAndStatus(String businessId, String status);

    List<BusinessDeploymentEntity> findByStatus(String status);

    List<BusinessDeploymentEntity> findByStatusOrderByDeployedAtDesc(String status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from BusinessDeploymentEntity d where d.id = :deploymentId")
    java.util.Optional<BusinessDeploymentEntity> findByIdForUpdateForDelete(@Param("deploymentId") String deploymentId);
}
