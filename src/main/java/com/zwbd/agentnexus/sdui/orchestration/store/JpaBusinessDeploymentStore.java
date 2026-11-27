package com.zwbd.agentnexus.sdui.orchestration.store;

import com.zwbd.agentnexus.sdui.orchestration.entity.BusinessDeploymentEntity;
import com.zwbd.agentnexus.sdui.orchestration.entity.InteractionTokenEntity;
import com.zwbd.agentnexus.sdui.orchestration.repo.BusinessDeploymentRepository;
import com.zwbd.agentnexus.sdui.orchestration.repo.InteractionTokenRepository;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantTransactions;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceBindings;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceStatus;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceDeploymentState;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentSnapshot;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceDeploymentSelection;
import com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan;
import com.zwbd.agentnexus.sdui.orchestration.plan.ScenePlanCodec;
import com.zwbd.agentnexus.common.web.GlobalContext;
import jakarta.persistence.EntityManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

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
 *       （见 {@code DeviceTenantScope}）。</li>
 * </ul>
 * <p>若不处理，第二种情况会读不到刚建的部署记录——表现为"设备明明在跑这个业务，平台却说没有部署"，
 * 而 HTTP 侧一切正常。M0 对拍里 D2 就是这个形态。因此凡是按 {@code deviceId} 进入的状态/活动部署
 * 方法，都经 {@code DeviceTenantTransactions} 先建立归属租户，再开启事务。</p>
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
    private final DeviceTenantTransactions deviceTransactions;
    private final EntityManager entityManager;

    public JpaBusinessDeploymentStore(BusinessDeploymentRepository deployments,
                                      InteractionTokenRepository tokens,
                                      DeviceTenantTransactions deviceTransactions,
                                      EntityManager entityManager) {
        this.deployments = deployments;
        this.tokens = tokens;
        this.deviceTransactions = deviceTransactions;
        this.entityManager = entityManager;
    }

    @Override
    @Transactional(isolation = Isolation.SERIALIZABLE)
    public DeploymentSnapshot create(String businessId,
                                    DeviceBindings slotBindings,
                             Map<String, FrozenScenePlan> frozenPlans) {
        return create(businessId, Map.of(), slotBindings, frozenPlans);
    }

    @Override
    @Transactional(isolation = Isolation.SERIALIZABLE)
    public DeploymentSnapshot create(String businessId,
                                    Map<String, Object> businessSnapshot,
                             DeviceBindings slotBindings,
                             Map<String, FrozenScenePlan> frozenPlans) {
        DeploymentSnapshot.validateForCreation(businessId, slotBindings, frozenPlans);
        BusinessDeploymentEntity entity = new BusinessDeploymentEntity();
        entity.setDeploymentSerial(nextDeploymentSerial(businessId));
        entity.setBusinessId(businessId);
        entity.setBusinessSnapshot(businessSnapshot == null ? new LinkedHashMap<>() : new LinkedHashMap<>(businessSnapshot));
        entity.setStatus(DeploymentSnapshot.STATUS_ACTIVE);
        entity.setSlotBindings(slotBindings);
        entity.setFrozenPlans(encodeFrozenPlans(frozenPlans));
        Map<String, DeviceStatus> pending = new LinkedHashMap<>();
        frozenPlans.keySet().forEach(deviceId -> pending.put(deviceId,
                new DeviceStatus(DeviceDeploymentState.SKIPPED, "awaiting_install", null)));
        entity.setDeviceStatuses(pending);
        entity.setStoppedAt(null);
        // saveAndFlush：返回的记录要带上库生成的 id 与 deployedAt（@CreationTimestamp 在 flush 时才赋值）
        deployments.saveAndFlush(entity);
        log.info("不可变部署快照已保存: deployment={}, business={}, devices={}",
                entity.getId(), businessId, frozenPlans.keySet());
        return toDeployment(entity);
    }

    private long nextDeploymentSerial(String businessId) {
        String userId = GlobalContext.getUserId();
        if (userId == null || userId.isBlank()) userId = GlobalContext.DEFAULT_USER_ID;
        Object result = entityManager.createNativeQuery("""
                INSERT INTO sdui_business_deployment_counter (user_id, business_id, next_serial)
                VALUES (:userId, :businessId, 2)
                ON CONFLICT (user_id, business_id)
                DO UPDATE SET next_serial = sdui_business_deployment_counter.next_serial + 1
                RETURNING next_serial - 1
                """)
                .setParameter("userId", userId)
                .setParameter("businessId", businessId)
                .getSingleResult();
        return ((Number) result).longValue();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<DeploymentSnapshot> find(String deploymentId) {
        if (deploymentId == null || deploymentId.isBlank()) {
            return Optional.empty();
        }
        return deployments.findById(deploymentId).map(JpaBusinessDeploymentStore::toDeployment);
    }

    @Override
    @Transactional
    public void delete(String deploymentId) {
        if (deploymentId == null || deploymentId.isBlank()) throw new IllegalArgumentException("deployment id is required");
        var entity = deployments.findByIdForUpdateForDelete(deploymentId)
                .orElseThrow(() -> new IllegalArgumentException("deployment not found: " + deploymentId));
        if (!DeploymentSnapshot.STATUS_STOPPED.equals(entity.getStatus())
                || entity.getDeviceStatuses().values().stream().anyMatch(status -> !status.status().isUninstalled())) {
            throw new IllegalStateException("部署仍有设备未卸载，请先完成卸载再删除记录");
        }
        var liveTokens = tokens.findByDeploymentIdAndRevokedAtIsNull(deploymentId);
        if (!liveTokens.isEmpty()) {
            LocalDateTime revokedAt = LocalDateTime.now();
            liveTokens.forEach(token -> token.setRevokedAt(revokedAt));
            tokens.saveAll(liveTokens);
        }
        deployments.delete(entity);
    }

    @Override
    @Transactional(readOnly = true)
    public DeploymentPage recent(int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw new IllegalArgumentException("deployment page must be non-negative and size must be 1..100");
        }
        var result = deployments.findAll(PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "deployedAt")));
        return new DeploymentPage(result.getContent().stream()
                .map(JpaBusinessDeploymentStore::toDeployment).toList(), page, size, result.getTotalElements());
    }

    @Override
    @Transactional(readOnly = true)
    public List<DeploymentSnapshot> recentOfBusiness(String businessId, int limit) {
        if (businessId == null || businessId.isBlank() || limit <= 0) {
            return List.of();
        }
        List<DeploymentSnapshot> result = new ArrayList<>();
        for (BusinessDeploymentEntity entity
                : deployments.findByBusinessIdOrderByDeployedAtDesc(businessId, PageRequest.of(0, limit))) {
            result.add(toDeployment(entity));
        }
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public DeploymentPage recentOfBusiness(String businessId, int page, int size) {
        if (businessId == null || businessId.isBlank()) {
            throw new IllegalArgumentException("business id is required");
        }
        if (page < 0 || size < 1 || size > 100) {
            throw new IllegalArgumentException("deployment page must be non-negative and size must be 1..100");
        }
        var result = deployments.findPageByBusinessIdOrderByDeployedAtDesc(businessId.strip(), PageRequest.of(page, size));
        return new DeploymentPage(result.getContent().stream()
                .map(JpaBusinessDeploymentStore::toDeployment).toList(), page, size, result.getTotalElements());
    }

    @Override
    @Transactional(readOnly = true)
    public List<DeploymentSnapshot> active() {
        List<DeploymentSnapshot> result = new ArrayList<>();
        for (BusinessDeploymentEntity entity : deployments.findByStatus(DeploymentSnapshot.STATUS_ACTIVE)) {
            result.add(toDeployment(entity));
        }
        return result;
    }

    @Override
    public Optional<DeploymentSnapshot> activeOfDevice(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return Optional.empty();
        }
        return deviceTransactions.executeReadOnly(deviceId, () -> DeviceDeploymentSelection.recoverable(
                deployments.findByStatusOrderByDeployedAtDesc(DeploymentSnapshot.STATUS_ACTIVE).stream()
                        .filter(entity -> entity.getSlotBindings() != null)
                        .filter(entity -> deviceId.equals(entity.getSlotBindings().local())
                                || entity.getSlotBindings().targets().contains(deviceId))
                        .map(JpaBusinessDeploymentStore::toDeployment).toList(), deviceId));
    }

    @Override
    public List<DeploymentSnapshot> activeAppliedOfDevice(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) return List.of();
        return deviceTransactions.executeReadOnly(deviceId, () -> deployments
                .findByStatusOrderByDeployedAtDesc(DeploymentSnapshot.STATUS_ACTIVE).stream()
                .filter(entity -> entity.getSlotBindings() != null)
                .filter(entity -> deviceId.equals(entity.getSlotBindings().local())
                        || entity.getSlotBindings().targets().contains(deviceId))
                .map(JpaBusinessDeploymentStore::toDeployment)
                .filter(deployment -> deployment.appliedConfigOf(deviceId).isPresent())
                .filter(deployment -> {
                    DeviceStatus state = deployment.deviceStatuses().get(deviceId);
                    return state != null && !state.status().isUninstallState();
                })
                .sorted((left, right) -> DeviceDeploymentSelection.compareInstallOrder(left, right, deviceId))
                .toList());
    }

    @Override
    public List<DeploymentSnapshot> recoverableOfDevice(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) return List.of();
        return deviceTransactions.executeReadOnly(deviceId, () -> deployments
                .findByStatusOrderByDeployedAtDesc(DeploymentSnapshot.STATUS_ACTIVE).stream()
                .filter(entity -> entity.getSlotBindings() != null)
                .filter(entity -> deviceId.equals(entity.getSlotBindings().local())
                        || entity.getSlotBindings().targets().contains(deviceId))
                .map(JpaBusinessDeploymentStore::toDeployment)
                .filter(deployment -> deployment.planOf(deviceId).isPresent())
                .filter(deployment -> {
                    DeviceStatus state = deployment.deviceStatuses().get(deviceId);
                    return state == null || !state.status().isUninstallState();
                })
                .sorted((left, right) -> DeviceDeploymentSelection.compareInstallOrder(left, right, deviceId))
                .toList());
    }

    @Override
    public List<DeploymentSnapshot> pendingUninstallsOfDevice(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) return List.of();
        return deviceTransactions.executeReadOnly(deviceId, () -> {
            List<DeploymentSnapshot> candidates = new ArrayList<>();
            for (String status : List.of(DeploymentSnapshot.STATUS_ACTIVE, DeploymentSnapshot.STATUS_STOPPED)) {
                deployments.findByStatusOrderByDeployedAtDesc(status).stream()
                        .filter(entity -> entity.getSlotBindings() != null)
                        .filter(entity -> deviceId.equals(entity.getSlotBindings().local())
                                || entity.getSlotBindings().targets().contains(deviceId))
                        .map(JpaBusinessDeploymentStore::toDeployment)
                        .filter(deployment -> {
                            DeviceStatus state = deployment.deviceStatuses().get(deviceId);
                            return state != null && state.status().isUninstallState()
                                    && !state.status().isUninstalled();
                        }).forEach(candidates::add);
            }
            return candidates;
        });
    }

    @Override
    public void updateDeviceStatus(String deploymentId, String deviceId, DeviceStatus status) {
        if (deploymentId == null || deploymentId.isBlank()
                || deviceId == null || deviceId.isBlank() || status == null) {
            return;
        }
        String normalizedDeviceId = deviceId.strip();
        deviceTransactions.execute(normalizedDeviceId,
                () -> deployments.findByIdForUpdate(deploymentId).ifPresent(entity -> {
            boolean active = DeploymentSnapshot.STATUS_ACTIVE.equals(entity.getStatus());
            boolean stopped = DeploymentSnapshot.STATUS_STOPPED.equals(entity.getStatus());
            if (!(active)
                    && !(stopped && status.status().isUninstallState())) {
                throw new IllegalStateException("cannot update device status for inactive deployment: " + deploymentId);
            }
            DeviceBindings bindings = entity.getSlotBindings();
            if (bindings == null || (!normalizedDeviceId.equals(bindings.local())
                    && !bindings.targets().contains(normalizedDeviceId))) {
                throw new IllegalArgumentException("device is not bound to deployment: " + normalizedDeviceId);
            }
            Map<String, DeviceStatus> statuses = entity.getDeviceStatuses() == null
                    ? new LinkedHashMap<>() : new LinkedHashMap<>(entity.getDeviceStatuses());
            statuses.put(normalizedDeviceId, status);
            entity.setDeviceStatuses(statuses);
            deployments.save(entity);
            log.info("逐台部署状态已更新: deployment={}, device={}, status={}, error={}",
                    deploymentId, normalizedDeviceId, status.status().value(), status.error());
        }));
    }

    @Override
    public void updateDeviceSyncStatus(String deploymentId, String deviceId,
                                       DeviceDeploymentState status, String error) {
        if (deploymentId == null || deploymentId.isBlank() || deviceId == null || deviceId.isBlank()
                || status == null || status.isUninstallState()) {
            return;
        }
        String normalizedDeviceId = deviceId.strip();
        deviceTransactions.execute(normalizedDeviceId,
                () -> deployments.findByIdForUpdate(deploymentId).ifPresent(entity -> {
                    if (!DeploymentSnapshot.STATUS_ACTIVE.equals(entity.getStatus())) return;
                    DeviceBindings bindings = entity.getSlotBindings();
                    if (bindings == null || (!normalizedDeviceId.equals(bindings.local())
                            && !bindings.targets().contains(normalizedDeviceId))) {
                        throw new IllegalArgumentException("device is not bound to deployment: " + normalizedDeviceId);
                    }
                    Map<String, DeviceStatus> statuses = entity.getDeviceStatuses() == null
                            ? new LinkedHashMap<>() : new LinkedHashMap<>(entity.getDeviceStatuses());
                    DeviceStatus previous = statuses.get(normalizedDeviceId);
                    if (previous == null || previous.appliedConfig() == null) return;
                    statuses.put(normalizedDeviceId, new DeviceStatus(status, error, previous.appliedConfig()));
                    entity.setDeviceStatuses(statuses);
                    deployments.save(entity);
                    log.info("设备重连部署状态已更新: deployment={}, device={}, status={}, error={}",
                            deploymentId, normalizedDeviceId, status.value(), error);
                }));
    }

    @Override
    public void beginDeviceInstall(String deploymentId, String deviceId) {
        if (deploymentId == null || deploymentId.isBlank() || deviceId == null || deviceId.isBlank()) {
            throw new IllegalArgumentException("deployment and device ids are required");
        }
        String normalizedDeviceId = deviceId.strip();
        deviceTransactions.execute(normalizedDeviceId,
                () -> deployments.findByIdForUpdate(deploymentId).ifPresentOrElse(entity -> {
                    if (!DeploymentSnapshot.STATUS_ACTIVE.equals(entity.getStatus())) {
                        throw new IllegalStateException("cannot install inactive deployment: " + deploymentId);
                    }
                    DeviceBindings bindings = entity.getSlotBindings();
                    if (bindings == null || (!normalizedDeviceId.equals(bindings.local())
                            && !bindings.targets().contains(normalizedDeviceId))) {
                        throw new IllegalArgumentException("device is not bound to deployment: " + normalizedDeviceId);
                    }
                    Map<String, DeviceStatus> statuses = entity.getDeviceStatuses() == null
                            ? new LinkedHashMap<>() : new LinkedHashMap<>(entity.getDeviceStatuses());
                    DeviceStatus previous = statuses.get(normalizedDeviceId);
                    if (previous != null && previous.hasActiveInstallLeaseAt(LocalDateTime.now())) {
                        throw new IllegalStateException("deployment_install_in_progress");
                    }
                    statuses.put(normalizedDeviceId, new DeviceStatus(DeviceDeploymentState.INSTALLING,
                            null, previous == null ? null : previous.appliedConfig()));
                    entity.setDeviceStatuses(statuses);
                    deployments.save(entity);
                }, () -> {
                    throw new IllegalArgumentException("deployment not found: " + deploymentId);
                }));
    }

    @Override
    @Transactional
    public Optional<DeploymentSnapshot> beginUninstall(String deploymentId) {
        if (deploymentId == null || deploymentId.isBlank()) {
            return Optional.empty();
        }
        return deployments.findByIdForUpdate(deploymentId).map(entity -> {
            Map<String, DeviceStatus> statuses = entity.getDeviceStatuses() == null
                    ? new LinkedHashMap<>() : new LinkedHashMap<>(entity.getDeviceStatuses());
            LocalDateTime now = LocalDateTime.now();
            if (statuses.values().stream().anyMatch(status -> status.hasActiveInstallLeaseAt(now))) {
                throw new IllegalStateException("cannot uninstall deployment while device installation is in progress: "
                        + deploymentId);
            }
            boolean changed = false;
            if (DeploymentSnapshot.STATUS_ACTIVE.equals(entity.getStatus())) {
                entity.setStatus(DeploymentSnapshot.STATUS_STOPPED);
                entity.setStoppedAt(LocalDateTime.now());
                changed = true;
            } else if (!DeploymentSnapshot.STATUS_STOPPED.equals(entity.getStatus())) {
                throw new IllegalStateException("cannot uninstall deployment with unknown status: "
                        + entity.getStatus());
            }

            for (String deviceId : entity.getFrozenPlans().keySet()) {
                DeviceStatus previous = statuses.get(deviceId);
                if (previous == null || !previous.status().isUninstallState()) {
                    boolean wasNeverApplied = previous == null
                            || (previous.status() == DeviceDeploymentState.SKIPPED
                                && previous.appliedConfig() == null)
                            || (previous.status() == DeviceDeploymentState.FAILED
                                && previous.appliedConfig() == null);
                    statuses.put(deviceId, new DeviceStatus(
                            wasNeverApplied ? DeviceDeploymentState.UNINSTALLED
                                    : DeviceDeploymentState.UNINSTALL_PENDING,
                            wasNeverApplied ? "not_applied" : null,
                            previous == null ? null : previous.appliedConfig()));
                    changed = true;
                }
            }
            List<InteractionTokenEntity> liveTokens = tokens.findByDeploymentIdAndRevokedAtIsNull(deploymentId);
            if (!liveTokens.isEmpty()) {
                LocalDateTime revokedAt = LocalDateTime.now();
                liveTokens.forEach(token -> token.setRevokedAt(revokedAt));
                tokens.saveAll(liveTokens);
            }
            if (changed) {
                entity.setDeviceStatuses(statuses);
                deployments.save(entity);
                log.info("部署已停用并登记逐设备卸载: deployment={}, business={}",
                        deploymentId, entity.getBusinessId());
            }
            return toDeployment(entity);
        });
    }

    private static DeploymentSnapshot toDeployment(BusinessDeploymentEntity entity) {
        return new DeploymentSnapshot(
                entity.getId(),
                entity.getBusinessId(),
                entity.getDeploymentSerial(),
                entity.getStatus(),
                entity.getSlotBindings(),
                entity.getBusinessSnapshot(),
                frozenPlans(entity.getBusinessId(), entity.getFrozenPlans()),
                entity.getDeviceStatuses(),
                entity.getDeployedAt(),
                entity.getStoppedAt());
    }

    private static Map<String, FrozenScenePlan> frozenPlans(String businessId, Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        Map<String, FrozenScenePlan> result = new LinkedHashMap<>();
        raw.forEach((deviceId, value) -> {
            if (!(value instanceof Map<?, ?> plan)) {
                throw new IllegalStateException("deployment frozen plan is not an object: " + deviceId);
            }
            result.put(deviceId, ScenePlanCodec.decode(businessId,
                    optionalObject(plan, "frozenPlans." + deviceId)));
        });
        return Map.copyOf(result);
    }

    private static Map<String, Object> encodeFrozenPlans(Map<String, FrozenScenePlan> source) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (source != null) {
            source.forEach((deviceId, plan) -> result.put(deviceId, ScenePlanCodec.toMap(
                    plan.triggers(), plan.scenes(), plan.platformSteps(), plan.uis())));
        }
        return result;
    }

    private static Map<String, Object> optionalObject(Object raw, String field) {
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalStateException(field + " is not an object");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, value) -> {
            if (!(key instanceof String stringKey)) {
                throw new IllegalStateException(field + " has a non-string key");
            }
            result.put(stringKey, value);
        });
        return result;
    }

}
