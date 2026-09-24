package com.zwbd.agentnexus.sdui.orchestration.store;

import com.zwbd.agentnexus.sdui.orchestration.entity.BusinessDeploymentEntity;
import com.zwbd.agentnexus.sdui.orchestration.entity.InteractionTokenEntity;
import com.zwbd.agentnexus.sdui.orchestration.repo.BusinessDeploymentRepository;
import com.zwbd.agentnexus.sdui.orchestration.repo.InteractionTokenRepository;
import com.zwbd.agentnexus.sdui.v2.session.DeviceTenantContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 部署记录的 JPA 实现（R9 / D3）。
 *
 * <h2>为什么写入前要建立租户</h2>
 * <p>部署记录是**租户表**（编辑器按登录用户隔离），但它的写入时机横跨两个线程：</p>
 * <ul>
 *   <li>创建部署：HTTP 线程，登录用户即租户，无需干预；</li>
 *   <li>updateDeviceStatus / activeOfDevice：**设备线程**，那里的租户退化成 {@code default}
 *       （见 {@code DeviceTenantContext}）。</li>
 * </ul>
 * <p>若不处理，第二种情况会读不到刚建的部署记录——表现为"设备明明在跑这个业务，平台却说没有部署"，
 * 而 HTTP 侧一切正常。M0 对拍里 D2 就是这个形态。因此凡是按 {@code deviceId} 进入的方法，
 * 一律先经 {@link DeviceTenantContext} 建立该设备的归属租户。</p>
 *
 * <h2>为什么逐台状态用"读改写"而不是 SQL 局部更新</h2>
 * <p>{@code deviceStatuses} 是一格 JSON，数据库无法局部更新。读改写在同一事务里完成，
 * 冲突窗口极小；而并发更新同一部署的不同设备本就是罕见路径（部署是编排动作，
 * 一台设备的失败不会并发触发另一台的状态写入）。用锁换简单是划算的：
 * 拆成关系表会让这份"形态仍在演进"的数据每次调整都变成一次迁移。</p>
 */
@Slf4j
@Component
public class JpaBusinessDeploymentStore implements BusinessDeploymentStore {

    private final BusinessDeploymentRepository deployments;
    private final InteractionTokenRepository tokens;
    private final DeviceTenantContext deviceTenant;

    public JpaBusinessDeploymentStore(BusinessDeploymentRepository deployments,
                                      InteractionTokenRepository tokens,
                                      DeviceTenantContext deviceTenant) {
        this.deployments = deployments;
        this.tokens = tokens;
        this.deviceTenant = deviceTenant;
    }

    @Override
    @Transactional
    public Deployment create(String businessId,
                             int businessVersion,
                             Map<String, Object> slotBindings,
                             Map<String, Object> frozenPlans) {
        BusinessDeploymentEntity entity = new BusinessDeploymentEntity();
        entity.setBusinessId(businessId);
        entity.setBusinessVersion(businessVersion);
        entity.setStatus(STATUS_ACTIVE);
        entity.setSlotBindings(copy(slotBindings));
        entity.setFrozenPlans(copy(frozenPlans));
        entity.setDeviceStatuses(new LinkedHashMap<>());
        // saveAndFlush：返回的记录要带上库生成的 id 与 deployedAt（@CreationTimestamp 在 flush 时才赋值）
        deployments.saveAndFlush(entity);
        log.info("部署记录已创建: deployment={}, business={}, version={}, devices={}",
                entity.getId(), businessId, businessVersion, entity.getFrozenPlans().keySet());
        return toDeployment(entity);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Deployment> find(String deploymentId) {
        if (deploymentId == null || deploymentId.isBlank()) {
            return Optional.empty();
        }
        return deployments.findById(deploymentId).map(JpaBusinessDeploymentStore::toDeployment);
    }

    @Override
    @Transactional(readOnly = true)
    public List<Deployment> recentOfBusiness(String businessId, int limit) {
        if (businessId == null || businessId.isBlank() || limit <= 0) {
            return List.of();
        }
        List<Deployment> result = new ArrayList<>();
        for (BusinessDeploymentEntity entity
                : deployments.findByBusinessIdOrderByDeployedAtDesc(businessId, PageRequest.of(0, limit))) {
            result.add(toDeployment(entity));
        }
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public List<Deployment> active() {
        List<Deployment> result = new ArrayList<>();
        for (BusinessDeploymentEntity entity : deployments.findByStatus(STATUS_ACTIVE)) {
            result.add(toDeployment(entity));
        }
        return result;
    }

    @Override
    public Optional<Deployment> activeOfDevice(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return Optional.empty();
        }
        // 租户必须在仓库方法开启事务之前建立；方法级 @Transactional 会过早绑定 default 租户。
        return deviceTenant.callWith(deviceId, () -> tokens
                .findFirstByDeviceIdAndRevokedAtIsNullOrderByIssuedAtDesc(deviceId)
                .map(InteractionTokenEntity::getDeploymentId)
                .filter(id -> id != null && !id.isBlank())
                .flatMap(deployments::findById)
                .filter(entity -> STATUS_ACTIVE.equals(entity.getStatus()))
                .map(JpaBusinessDeploymentStore::toDeployment));
    }

    @Override
    @Transactional
    public void updateDeviceStatus(String deploymentId, String deviceId, String status, String error,
                                   Map<String, Object> appliedConfig) {
        if (deploymentId == null || deviceId == null) {
            return;
        }
        deployments.findById(deploymentId).ifPresent(entity -> {
            Map<String, Object> statuses = entity.getDeviceStatuses() == null
                    ? new LinkedHashMap<>() : new LinkedHashMap<>(entity.getDeviceStatuses());
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("status", status);
            // 显式写 null 而不是省略键：省略会让"成功"与"还没跑过"在 JSON 里长得一样
            entry.put("error", error);
            if (appliedConfig != null) {
                entry.put("appliedConfig", appliedConfig);
            }
            statuses.put(deviceId, entry);
            entity.setDeviceStatuses(statuses);
            deployments.save(entity);
            log.info("逐台部署状态已更新: deployment={}, device={}, status={}, error={}",
                    deploymentId, deviceId, status, error);
        });
    }

    @Override
    @Transactional
    public void markStopped(String deploymentId) {
        if (deploymentId == null) {
            return;
        }
        deployments.findById(deploymentId).ifPresent(entity -> {
            entity.setStatus(STATUS_STOPPED);
            entity.setStoppedAt(LocalDateTime.now());
            deployments.save(entity);
            log.info("部署已卸下: deployment={}, business={}", deploymentId, entity.getBusinessId());
        });
    }

    private static Map<String, Object> copy(Map<String, Object> source) {
        return source == null ? new LinkedHashMap<>() : new LinkedHashMap<>(source);
    }

    private static Deployment toDeployment(BusinessDeploymentEntity entity) {
        return new Deployment(
                entity.getId(),
                entity.getBusinessId(),
                entity.getBusinessVersion() == null ? 0 : entity.getBusinessVersion(),
                entity.getStatus(),
                copy(entity.getSlotBindings()),
                copy(entity.getFrozenPlans()),
                copy(entity.getDeviceStatuses()),
                entity.getDeployedAt(),
                entity.getStoppedAt());
    }
}
