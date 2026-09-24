package com.zwbd.agentnexus.sdui.orchestration.repo;

import com.zwbd.agentnexus.sdui.orchestration.entity.BusinessDeploymentEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 部署记录仓库。
 *
 * <p>{@code slotBindings} / {@code frozenPlans} 是 JSON，**不在这里按内容查询**：
 * "这台设备当前装着哪个部署"由 token 反查（token 行上带 {@code deploymentId}），
 * 而不是扫描所有部署记录的 JSON——后者没有索引，且会随部署次数线性变慢。</p>
 */
public interface BusinessDeploymentRepository extends JpaRepository<BusinessDeploymentEntity, String> {

    /** 某业务的部署历史，按部署时间倒序。带 {@link Pageable} 是为了把"最近 N 条"交给数据库截断。 */
    List<BusinessDeploymentEntity> findByBusinessIdOrderByDeployedAtDesc(String businessId,
                                                                        Pageable pageable);

    List<BusinessDeploymentEntity> findByBusinessIdAndStatus(String businessId, String status);

    List<BusinessDeploymentEntity> findByStatus(String status);
}
