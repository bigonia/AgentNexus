package com.zwbd.agentnexus.sdui.orchestration.store;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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
 * <p>设备 → 部署的查询走 {@link #activeOfDevice}，它按 token 反查而不是扫描 JSON 列。
 * 这里不提供 {@code findWhereSlotEquals(...)} 之类的入口：那会诱导调用方写出全表扫描，
 * 且把"绑定关系"这份真值复制到了第二个地方。</p>
 */
public interface BusinessDeploymentStore {

    /** 终态。 */
    String STATUS_ACTIVE = "active";
    String STATUS_STOPPED = "stopped";

    /**
     * 一份部署记录。
     *
     * @param frozenPlans   {@code deviceId → {scenes, flows, entries}}；只对"被分到了计划"的设备有键
     * @param deviceStatuses {@code deviceId → {status, error, appliedConfig?}}；成功时固化实际下发的配置
     */
    record Deployment(String id,
                      String businessId,
                      int businessVersion,
                      String status,
                      Map<String, Object> slotBindings,
                      Map<String, Object> frozenPlans,
                      Map<String, Object> deviceStatuses,
                      LocalDateTime deployedAt,
                      LocalDateTime stoppedAt) {

        public boolean isActive() {
            return STATUS_ACTIVE.equals(status);
        }

        /**
         * 某台设备被分到的冻结计划；没有键时为空。
         *
         * <p>"被分到"与"装成功"是两件事：离线设备也有计划（只是没下发成功），
         * 它的结果在 {@link #deviceStatuses} 里。</p>
         */
        @SuppressWarnings("unchecked")
        public Optional<Map<String, Object>> planOf(String deviceId) {
            if (deviceId == null || frozenPlans == null) {
                return Optional.empty();
            }
            return frozenPlans.get(deviceId) instanceof Map<?, ?> plan
                    ? Optional.of((Map<String, Object>) plan) : Optional.empty();
        }

        /** 本次部署涉及的全部设备 id：计划与状态两处键的并集。 */
        public java.util.Set<String> deviceIds() {
            java.util.Set<String> ids = new java.util.LinkedHashSet<>();
            if (frozenPlans != null) {
                ids.addAll(frozenPlans.keySet());
            }
            if (deviceStatuses != null) {
                ids.addAll(deviceStatuses.keySet());
            }
            if (slotBindings != null) {
                slotBindings.values().stream()
                        .filter(String.class::isInstance)
                        .map(String.class::cast)
                        .forEach(ids::add);
            }
            return ids;
        }

        /** 只恢复规则确已下发的设备，且读取实际下发的含 token 快照。 */
        @SuppressWarnings("unchecked")
        public Optional<Map<String, Object>> appliedConfigOf(String deviceId) {
            if (!isActive() || deviceStatuses == null || deviceId == null) {
                return Optional.empty();
            }
            Object raw = deviceStatuses.get(deviceId);
            if (!(raw instanceof Map<?, ?> status)) {
                return Optional.empty();
            }
            Object config = status.get("appliedConfig");
            return config instanceof Map<?, ?> map
                    ? Optional.of((Map<String, Object>) map) : Optional.empty();
        }
    }

    /**
     * 新建一条部署记录。
     *
     * <p>{@code businessVersion} 应当是 {@code BusinessDefinitionStore.save} 刚返回的那个版本号
     * ——冻结的是"保存那一刻的那一版"，不是"部署这一刻的当前版"。</p>
     */
    Deployment create(String businessId,
                      int businessVersion,
                      Map<String, Object> slotBindings,
                      Map<String, Object> frozenPlans);

    Optional<Deployment> find(String deploymentId);

    /** 某业务的部署历史，按部署时间倒序。 */
    List<Deployment> recentOfBusiness(String businessId, int limit);

    /** 全部仍装着的部署。编辑器"已部署"视图与 M8 的逐台重试用。 */
    List<Deployment> active();

    /**
     * 某台设备此刻装着的部署；没有则为空。
     *
     * <p>按该设备最近签发的有效 token 反查（见 {@code InteractionTokenRepository}），
     * 而不是扫描部署记录的 JSON。设备线程（无租户）可安全调用。</p>
     */
    Optional<Deployment> activeOfDevice(String deviceId);

    /**
     * 更新单台设备在这一部署里的结果。
     *
     * <p>{@code status} 为 {@code ok} / {@code failed} / {@code skipped}（离线未下发）。
     * {@code error} 为空表示成功。规则已下发时 {@code appliedConfig} 是含 token 的实际配置；
     * **不触碰其它设备的状态**（R17）。</p>
     */
    void updateDeviceStatus(String deploymentId, String deviceId, String status, String error,
                            Map<String, Object> appliedConfig);

    /** 整体标记为已卸下，并记停用时间。 */
    void markStopped(String deploymentId);
}
