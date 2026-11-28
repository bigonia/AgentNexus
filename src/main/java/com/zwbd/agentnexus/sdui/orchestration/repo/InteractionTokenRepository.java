package com.zwbd.agentnexus.sdui.orchestration.repo;

import com.zwbd.agentnexus.sdui.orchestration.entity.InteractionTokenEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 交互 token 仓库。
 *
 * <p>注意它<b>不是</b>租户表（见 {@code InteractionTokenEntity} 的类注释），所以这里的查询
 * 天然不会被租户过滤——设备线程（无租户）能正常反查，这正是设计意图。</p>
 *
 * <p>撤销一律用**标记**（写 {@code revokedAt}）而不是删除：留着行才能回答
 * "这个 token 为什么不管用"，而"找不到"和"已作废"是两个完全不同的结论。
 * 因此这里的每个读取方法都带 {@code RevokedAtIsNull} 后缀，名字本身就说明它只看有效行。</p>
 *
 * <p>没有写批量 {@code @Modifying update}：单设备有效 token 数有上界
 * （≤8 规则组 × 16 绑定 × 响应数），逐行标记既够用又能顺带拿到"撤销了哪些"的清单，
 * 而批量 update 拿不到。少一条代码路径，也少一处"空集合拼进 {@code in ()}"的坑。</p>
 */
public interface InteractionTokenRepository extends JpaRepository<InteractionTokenEntity, String> {

    Optional<InteractionTokenEntity> findByTokenAndRevokedAtIsNull(String token);

    List<InteractionTokenEntity> findByDeviceIdAndRevokedAtIsNull(String deviceId);

    /**
     * 该设备最近签发且仍然有效的 token。
     *
     * <p>它是"这台设备此刻装着哪份部署"的唯一入口：部署表里的 {@code slotBindings} / {@code frozenPlans}
     * 是 JSON，按内容扫描既没有索引、又会随部署次数线性变慢；而 token 行的 {@code deployment_id}
     * 上有索引，且"设备上有有效 token"本身就等价于"有部署生效"（卸下会把 token 全部撤销）。</p>
     */
    Optional<InteractionTokenEntity> findFirstByDeviceIdAndRevokedAtIsNullOrderByIssuedAtDesc(
            String deviceId);

    List<InteractionTokenEntity> findByDeploymentIdAndRevokedAtIsNull(String deploymentId);

    List<InteractionTokenEntity> findByDeploymentIdAndDomainAndRevokedAtIsNull(String deploymentId, String domain);

    List<InteractionTokenEntity> findByDeviceIdAndDeploymentIdAndFlowKeyAndDomainAndRevokedAtIsNull(
            String deviceId, String deploymentId, String flowKey, String domain);

    long countByDeviceIdAndRevokedAtIsNull(String deviceId);

    long countByDomainAndRevokedAtIsNull(String domain);

    boolean existsByToken(String token);
}
