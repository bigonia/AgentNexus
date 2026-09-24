package com.zwbd.agentnexus.sdui.orchestration.model;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 一个业务定义：{@code devices} + {@code uis[]} + {@code flows[]} + {@code mirror}。
 *
 * <p>它是平台侧的**编排模型**，取代旧的节点图 {@code NodeWorkflowDefinition}
 * （{@code nodes} / {@code edges} / {@code slots} / {@code uiTemplates}）。形态与字段名以
 * [业务模型](../../../../../../../../docs/sdui/BUSINESS_MODEL.md) §14 的完整配置样例为准。</p>
 *
 * <p>模型上不存在的东西（都对应一条已裁决的决策）：{@code edges}（R1）、{@code present}（R15/R1）、
 * {@code onError}（失败即中止，R27）、{@code slots} 任意多角色（收敛为两槽位，R22）、
 * {@code schedule}（本期不做）、{@code {"$ref": nodeId}}（换成 {@code @name}，D2）、
 * {@code steps[].nodeId}（步骤只需动作 + 参数 + 产出）。</p>
 *
 * @param id      业务 id
 * @param name    业务名
 * @param devices 设备槽位声明
 * @param uis     界面资源；**第一个即初始界面**（不单独标记）
 * @param flows   环节；**首个环节没有 entry**（R21）
 * @param mirror  是否生成镜像配置；**单设备时自动失效**（R23）
 */
public record BusinessDefinition(String id,
                                 String name,
                                 DeviceSlots devices,
                                 List<UiResource> uis,
                                 List<Flow> flows,
                                 boolean mirror) {

    public BusinessDefinition {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("业务 id 不能为空");
        }
        id = id.trim();
        devices = devices == null ? DeviceSlots.LOCAL_ONLY : devices;
        uis = uis == null ? List.of() : ModelCollections.immutable(uis);
        flows = flows == null ? List.of() : ModelCollections.immutable(flows);
    }

    public static BusinessDefinition of(String id, String name, DeviceSlots devices,
                                        List<UiResource> uis, List<Flow> flows, boolean mirror) {
        return new BusinessDefinition(id, name, devices, uis, flows, mirror);
    }

    /**
     * 初始界面：**第一个配置的界面就是初始界面**（业务模型 §4）。
     *
     * <p>装上成功 = 显示这个业务的第一个界面并激活其规则（R16），所以这个位置必须有唯一真值来源。</p>
     */
    public Optional<UiResource> initialUi() {
        return uis.isEmpty() ? Optional.empty() : Optional.of(uis.get(0));
    }

    /** 首个环节：没有触发器、由平台在部署时激活的那个。 */
    public Optional<Flow> initialFlow() {
        return flows.stream().filter(Flow::isInitial).findFirst();
    }

    public Optional<UiResource> ui(String key) {
        if (key == null) {
            return Optional.empty();
        }
        String normalized = key.trim();
        return uis.stream().filter(resource -> resource.key().equals(normalized)).findFirst();
    }

    public Optional<Flow> flow(String key) {
        if (key == null) {
            return Optional.empty();
        }
        String normalized = key.trim();
        return flows.stream().filter(flow -> flow.key().equals(normalized)).findFirst();
    }

    /**
     * 业务是否**用到对端**——决定 M4 的对端绑定是"必须"还是"允许为空"（R22 条件式校验）。
     *
     * <p>三个来源任一成立即算用到：声明了 target 槽位、有步骤目标是对端、有界面的归属是对端。</p>
     */
    public boolean usesTarget() {
        if (devices.declaresTarget()) {
            return true;
        }
        boolean stepUsesTarget = flows.stream()
                .anyMatch(flow -> flow.deviceTargets().contains(DeviceRole.TARGET));
        if (stepUsesTarget) {
            return true;
        }
        return uis.stream().anyMatch(resource -> resource.ownedBy(DeviceRole.TARGET));
    }

    /**
     * 镜像是否**实际生效**：声明了 {@code mirror} 且不是单设备形态（R23）。
     *
     * <p>单设备配置下镜像自动失效——槽位互换没有可换的对象。</p>
     */
    public boolean mirrorEffective() {
        return mirror && !devices.isSingleDevice();
    }

    /** 所有环节引用的界面 key，按出现顺序去重。 */
    public Set<String> referencedUiKeys() {
        Set<String> keys = new LinkedHashSet<>();
        flows.forEach(flow -> keys.addAll(flow.referencedUis()));
        return keys;
    }

    /** 界面的归属：key → 槽位。 */
    public Map<String, DeviceRole> uiOwners() {
        Map<String, DeviceRole> owners = new LinkedHashMap<>();
        uis.forEach(resource -> owners.put(resource.key(), resource.owner()));
        return owners;
    }

    /** 所有外部触发器的对外方法名 → 环节 key。M2 的路由与唯一性校验用它。 */
    public Map<String, String> externalEntryNames() {
        Map<String, String> names = new LinkedHashMap<>();
        for (Flow flow : flows) {
            FlowEntry entry = flow.entry();
            if (entry != null && entry.isExternal() && entry.name() != null && !entry.name().isBlank()) {
                names.put(entry.name().trim(), flow.key());
            }
        }
        return names;
    }

    /** 换名（业务 id 不变）。 */
    public BusinessDefinition withName(String newName) {
        return new BusinessDefinition(id, newName, devices, uis, flows, mirror);
    }

    /** 整体替换环节——镜像生成、编辑器保存都走这里。 */
    public BusinessDefinition withFlows(List<Flow> newFlows) {
        return new BusinessDefinition(id, name, devices, uis, newFlows, mirror);
    }

    public BusinessDefinition withUis(List<UiResource> newUis) {
        return new BusinessDefinition(id, name, devices, newUis, flows, mirror);
    }

    public BusinessDefinition withMirror(boolean newMirror) {
        return new BusinessDefinition(id, name, devices, uis, flows, newMirror);
    }
}
