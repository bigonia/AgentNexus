package com.zwbd.agentnexus.sdui.orchestration.repo;

import com.zwbd.agentnexus.sdui.orchestration.entity.BusinessRunEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 执行记录仓库。保留策略（最近 N 条 / N 天，R19）由这里提供的删除能力承担。
 */
public interface BusinessRunRepository extends JpaRepository<BusinessRunEntity, String> {

    List<BusinessRunEntity> findByDeviceIdOrderByStartedAtDesc(String deviceId, Pageable pageable);

    List<BusinessRunEntity> findByDeploymentIdOrderByStartedAtDesc(String deploymentId, Pageable pageable);

    Page<BusinessRunEntity> findAllByDeploymentIdOrderByStartedAtDesc(String deploymentId, Pageable pageable);

    List<BusinessRunEntity> findByBusinessIdOrderByStartedAtDesc(String businessId, Pageable pageable);

    /**
     * 按调用标识找同一次交互的记录。取**最早**的一条：幂等键重复投递时，
     * 第一条才是"这次交互真正开始于何时"，后到的那些（并发窗口内的罕见重复）不该改写这个答案。
     */
    Optional<BusinessRunEntity> findFirstByDeviceIdAndInvocationIdOrderByStartedAtAsc(String deviceId,
                                                                                     String invocationId);

    Optional<BusinessRunEntity> findFirstByDeviceIdAndDeploymentIdAndFlowKeyAndStatusAndContinuationPositionIsNotNullOrderByStartedAtDesc(
            String deviceId, String deploymentId, String flowKey, String status);

    List<BusinessRunEntity> findByDeviceIdAndStatusAndContinuationPositionIsNotNullOrderByStartedAtDesc(
            String deviceId, String status);

    List<BusinessRunEntity> findByDeviceIdAndStatusAndContinuationPositionIsNullOrderByStartedAtDesc(
            String deviceId, String status);

    Optional<BusinessRunEntity> findFirstByDeviceIdAndDeploymentIdAndFlowKeyAndStatusAndContinuationKindOrderByStartedAtDesc(
            String deviceId, String deploymentId, String flowKey, String status, String continuationKind);

    List<BusinessRunEntity> findByDeviceIdAndStatusAndContinuationKindOrderByStartedAtAsc(
            String deviceId, String status, String continuationKind);

    List<BusinessRunEntity> findByDeviceIdAndStatusAndContinuationKindIsNullOrderByStartedAtDesc(
            String deviceId, String status);

    @Query(value = "select id, device_id from sdui_business_run "
            + "where status = 'running' and continuation_kind = 'EXTERNAL_REPORT' "
            + "and continuation_created_at_ms < :cutoff order by continuation_created_at_ms asc limit :limit",
            nativeQuery = true)
    @Transactional(readOnly = true)
    List<Object[]> findExpiredExternalReportWaitIdentities(@Param("cutoff") long cutoffMillis,
                                                           @Param("limit") int limit);

    /**
     * 按时间清理（R19）。**只删终态记录**：把还在 {@code running} 的行删掉，
     * 会让一次进行中的交互失去可观测性，而这正是排障时最需要的那条。
     */
    @Modifying
    @Query("delete from BusinessRunEntity r where r.status in ('passed', 'failed') "
            + "and r.continuationKind is null and r.completedAt is not null and r.completedAt < :cutoff")
    int deleteCompletedBefore(@Param("cutoff") LocalDateTime cutoff);

    /** Global maintenance-only delete. It returns no tenant data and never touches running rows. */
    @Modifying
    @Query(value = "delete from sdui_business_run where status in ('passed', 'failed') "
            + "and continuation_kind is null and completed_at is not null and completed_at < :cutoff",
            nativeQuery = true)
    int deleteAllTenantsCompletedBefore(@Param("cutoff") LocalDateTime cutoff);
}
