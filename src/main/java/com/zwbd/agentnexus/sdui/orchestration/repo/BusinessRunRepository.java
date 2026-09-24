package com.zwbd.agentnexus.sdui.orchestration.repo;

import com.zwbd.agentnexus.sdui.orchestration.entity.BusinessRunEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 执行记录仓库。保留策略（最近 N 条 / N 天，R19）由这里提供的删除能力承担。
 */
public interface BusinessRunRepository extends JpaRepository<BusinessRunEntity, String> {

    List<BusinessRunEntity> findByDeviceIdOrderByStartedAtDesc(String deviceId, Pageable pageable);

    List<BusinessRunEntity> findByBusinessIdOrderByStartedAtDesc(String businessId, Pageable pageable);

    /**
     * 按调用标识找同一次交互的记录。取**最早**的一条：幂等键重复投递时，
     * 第一条才是"这次交互真正开始于何时"，后到的那些（并发窗口内的罕见重复）不该改写这个答案。
     */
    Optional<BusinessRunEntity> findFirstByDeviceIdAndInvocationIdOrderByStartedAtAsc(String deviceId,
                                                                                     String invocationId);

    /**
     * 按时间清理（R19）。**只删终态记录**：把还在 {@code running} 的行删掉，
     * 会让一次进行中的交互失去可观测性，而这正是排障时最需要的那条。
     */
    @Modifying
    @Query("delete from BusinessRunEntity r where r.completedAt is not null and r.completedAt < :cutoff")
    int deleteCompletedBefore(@Param("cutoff") LocalDateTime cutoff);
}
