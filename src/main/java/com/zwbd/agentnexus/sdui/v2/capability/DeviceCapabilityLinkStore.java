package com.zwbd.agentnexus.sdui.v2.capability;

import java.util.Map;

/**
 * 设备 → 它声明过的能力 Schema 的关联（v2 侧端口，增量 1）。
 *
 * <h2>它解决的现象</h2>
 * <p>此前"这台设备支持什么"只在设备**当前在线协商**时读得到（{@link CapabilityRegistryV2#schemaFor}）。
 * 平台重启或设备离线后，编辑期的编译、诊断与动作清单就只能空着——业务模型 §10 要求
 * "能力快照要留存，否则设备离线时无法配置、也无法预检"。</p>
 *
 * <h2>与 {@link CapabilitySnapshotStore} 的分工</h2>
 * <p>存放处按内容寻址（{@code kind + hash}）回答"这份字节是什么"；本端口回答
 * "**这台设备用的是哪一份**"。缺了后者，留存下来的快照没有任何入口能装回设备身上。</p>
 *
 * <p><b>它不参与下发门禁</b>：{@code schemaFor} 仍然是"此刻协商态"的唯一出口，
 * 只有编辑期（编译 / 诊断 / 清单）才用 {@code knownSchemaFor} 读留存关联——见
 * {@link CapabilityRegistryV2#knownSchemaFor} 的注释。</p>
 */
public interface DeviceCapabilityLinkStore {

    /** 记录"这台设备声明的是这份 Schema"。同一 {@code (deviceId, kind)} 幂等覆盖。 */
    void link(String deviceId, SchemaKind kind, String hash);

    /** 这台设备当前关联的各 {@code kind} → {@code hash}；没有关联时返回空表。 */
    Map<SchemaKind, String> linksOf(String deviceId);
}
