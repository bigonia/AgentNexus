package com.zwbd.agentnexus.sdui.capability.contract;

import java.util.Map;

/**
 * 设备 → 它声明过的能力 Schema 的关联（增量 1，2026-09-30）。
 *
 * <h2>为什么要单独一层</h2>
 * <p>{@link CapabilitySnapshotPort} 是内容寻址的（{@code kind + hash}），它只回答"这份字节是什么"。
 * 本端口回答"**哪台设备用的是哪一份**"——没有它，平台重启或设备离线之后就无法把能力装回设备身上，
 * 编辑期的编译、诊断与动作清单只能等设备重新上线（业务模型 §10 的缺口："能力快照要留存，
 * 否则设备离线时无法配置、也无法预检"）。</p>
 *
 * <h2>为什么 {@code kind} 在这里是字符串</h2>
 * <p>本端口属于协议无关的能力契约层，不知道 v2 的 {@code SchemaKind} 枚举；
 * 到 v2 那一侧的转换由 {@code V2DeviceCapabilityLinkAdapter} 承担，与快照端口保持同一形状。</p>
 */
public interface DeviceCapabilityLinkPort {

    /**
     * 记录"这台设备声明的是这份 Schema"。同一 {@code (deviceId, kind)} 重复写入应幂等覆盖，
     * 因为设备再次握手可能声明新的 hash。
     */
    void link(String deviceId, String kind, String hash);

    /**
     * 这台设备当前关联的各 {@code kind} → {@code hash}。
     *
     * @return 没有关联时返回空表；不做任何"猜一份"的兜底
     */
    Map<String, String> hashesOf(String deviceId);
}
