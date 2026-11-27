package com.zwbd.agentnexus.sdui.orchestration.contract;

import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceBindings;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceStatus;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentSnapshot;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan;

/**
 * 部署记录的存放处（R9 落库清单的第 3 项）。
 *
 * <h2>这张表是"运行时的事实"，不是"配置的副本"</h2>
 * <p>D3 把它定成运行时唯一可信来源：设备当时收到什么、被计划执行什么，全在这里冻结；
 * 运行时**只读这里**，绝不回读当前定义重新求值。原因是设备已经按旧配置在跑了，
 * 实时求值必然与设备上的现实漂移——而漂移表现为"平台上看着对、设备上行为不对"。</p>
 *
 * <h2>逐台状态为什么不回滚</h2>
 * <p>R17 / R19：一次部署到多台设备，某台离线或拒绝，只更新那一台的状态，
 * 已经装好的那几台**不动**。所以状态是"逐台一格 JSON"，不是一个整体字段——
 * 整体字段会逼着调用方用"最后写入者的状态"代表全部设备，那正是需要避免的。</p>
 *
 * <h2>为什么没有"按内容查部署"的方法</h2>
 * <p>设备 → 部署的查询统一走 {@link #activeOfDevice}，由持久化适配器在设备租户内
 * 依据绑定及实际下发生效时间选择，调用方不自行猜测设备归属。</p>
 */
public interface BusinessDeploymentStore {

    record DeploymentPage(List<DeploymentSnapshot> items, int page, int size, long totalElements) { }

    /**
     * 保存部署记录；运行身份由部署快照 ID 标识，与业务定义编辑修订号无关。
     */
    DeploymentSnapshot create(String businessId,
                      DeviceBindings slotBindings,
                      Map<String, FrozenScenePlan> frozenPlans);

    /** Persist the complete editable definition alongside its compiled per-device execution plans. */
    default DeploymentSnapshot create(String businessId,
                                      Map<String, Object> businessSnapshot,
                                      DeviceBindings slotBindings,
                                      Map<String, FrozenScenePlan> frozenPlans) {
        return create(businessId, slotBindings, frozenPlans);
    }

    Optional<DeploymentSnapshot> find(String deploymentId);

    void delete(String deploymentId);

    /** Tenant-scoped deployment history ordered newest first. */
    DeploymentPage recent(int page, int size);

    /** 某业务的部署历史，按部署时间倒序。 */
    List<DeploymentSnapshot> recentOfBusiness(String businessId, int limit);

    DeploymentPage recentOfBusiness(String businessId, int page, int size);

    /** 全部仍装着的部署。编辑器"已部署"视图与 M8 的逐台重试用。 */
    List<DeploymentSnapshot> active();

    /**
     * 某台设备此刻装着的部署；没有则为空。
     *
     * <p>优先选择该设备最近 ACK 的配置；尚无生效配置时选择最新冻结计划。
     * 设备线程（无租户）可安全调用。</p>
     */
    Optional<DeploymentSnapshot> activeOfDevice(String deviceId);

    /** All active, successfully applied deployment instances for a device, oldest first. */
    List<DeploymentSnapshot> activeAppliedOfDevice(String deviceId);

    /** All active device plans that may be installed or restored, including never-applied/failed plans. */
    List<DeploymentSnapshot> recoverableOfDevice(String deviceId);

    /** Stopped or active deployments whose device-side instance uninstall is still pending. */
    List<DeploymentSnapshot> pendingUninstallsOfDevice(String deviceId);

    /**
     * 更新单台设备在这一部署里的结果。
     *
     * <p>{@code status} 为 {@code ok} / {@code failed} / {@code skipped}（离线未下发）。
     * {@code error} 为空表示成功。规则已下发时 {@code appliedConfig} 是含 token 的实际配置；
     * **不触碰其它设备的状态**（R17）。</p>
     */
    void updateDeviceStatus(String deploymentId, String deviceId, DeviceStatus status);

    /** Update reconnect confirmation while retaining the last acknowledged configuration snapshot. */
    void updateDeviceSyncStatus(String deploymentId, String deviceId,
                                com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceDeploymentState status,
                                String error);

    /** Persist an install lease before sending configuration; uninstall refuses while any lease is active. */
    void beginDeviceInstall(String deploymentId, String deviceId);

    /** Stop the deployment and persist per-device uninstall work before contacting terminals. */
    Optional<DeploymentSnapshot> beginUninstall(String deploymentId);
}
