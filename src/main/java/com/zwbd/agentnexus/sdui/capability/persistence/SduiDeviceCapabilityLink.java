package com.zwbd.agentnexus.sdui.capability.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * 设备 → 它声明过的能力 Schema 的关联（增量 1，2026-09-30）。
 *
 * <h2>它补的是哪一段</h2>
 * <p>{@link CapabilitySnapshotEntity} 是**内容寻址**的（{@code kind + hash}），回答"这份字节是什么"；
 * 本表回答"**哪台设备用的是哪一份**"。缺了这一段，平台重启或设备离线后就无法把能力装回具体设备身上，
 * 编辑期的编译、诊断与动作清单只能等设备重新上线——这正是业务模型 §10 登记的缺口
 * （"能力快照要留存，否则设备离线时无法配置、也无法预检"）。</p>
 *
 * <h2>为什么按 {@code (device_id, kind)} 建主键</h2>
 * <p>command 与 ui 是两份独立协商、独立缓存、独立校验的 Schema（终端接入指南 §3.1），
 * 各有自己的 hash 与生命周期。一个列塞两份表达不了，所以每个 {@code kind} 一行。</p>
 *
 * <h2>为什么这张表没有租户列</h2>
 * <p>设备归属由 {@code sdui_device.user_id} 表达，本表只记"这台设备声明过什么"。租户边界在读取侧
 * 按设备归属过滤，不在这里复制一份 owner——两处都存会带来不一致，而这里不是权限判定的地方。</p>
 */
@Data
@Entity
@Table(name = "sdui_device_capability_link")
@IdClass(SduiDeviceCapabilityLink.Key.class)
public class SduiDeviceCapabilityLink {

    @Id
    @Column(name = "device_id", nullable = false, length = 64)
    private String deviceId;

    /** 与 {@link CapabilitySnapshotEntity#getKind()} 同源：{@code command} / {@code ui}。 */
    @Id
    @Column(name = "kind", nullable = false, length = 16)
    private String kind;

    /** 指向 {@code sdui_capability_snapshot} 的 {@code (kind, hash)}。 */
    @Column(name = "hash", nullable = false, length = 80)
    private String hash;

    /** 这条关联最后一次被写入的时间；不代表 Schema 的生效时间。 */
    @Column(name = "linked_at")
    private LocalDateTime linkedAt;

    /** 复合主键。{@code equals} / {@code hashCode} 都必填，否则 Hibernate 无法做标识比较。 */
    public record Key(String deviceId, String kind) implements Serializable {
        public Key {
            Objects.requireNonNull(deviceId);
            Objects.requireNonNull(kind);
        }
    }
}
