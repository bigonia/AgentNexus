package com.zwbd.agentnexus.sdui.capability.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.Data;
import org.hibernate.annotations.CreationTimestamp;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * 能力快照：终端上报过的那份 Schema 的**原始字节**（R25）。
 *
 * <h2>为什么必须落库</h2>
 * <p>R25 要求"能力快照必须留存（此前只有内存缓存）"，理由是**设备离线时仍可配置与预检**。
 * 内存缓存在平台重启后一律消失，于是重启后每台设备都要重新上传两份 Schema 才能被配置——
 * 而设备可能正处在离线状态，用户会看到"明明这台设备配过，现在却不知道它支持什么"。</p>
 *
 * <h2>为什么存原始字节而不是解析结果</h2>
 * <p>终端接入指南 §3.1 的复用条件是"**只有缓存字节重新计算的 SHA-256 与 hello 中的 hash 一致时
 * 才能复用**"。也就是说 hash 的权威定义是**终端发来的那份字节**，不是平台重新序列化的结果——
 * JSON 的键序、空白、数字写法都会改变哈希。存一份平台自己序列化的 JSON，重启后算出来的 hash
 * 几乎必然与终端声明的不同，缓存会**静默失效**：看上去存了，实际一次也命不中。</p>
 *
 * <h2>为什么这张表既没有 {@code @TenantId} 也没有 owner 列</h2>
 * <p>它是**内容寻址**的：{@code (kind, hash)} 唯一决定内容，同一份 Schema 无论被哪台设备、
 * 哪个租户上报，字节都完全一样。它描述的是"这种终端固件支持什么"，而不是"谁的数据"。
 * 加租户列只会让设备线程（无租户）读不到它，却没有增加任何隔离——因为它本来就不是谁的私有数据。</p>
 */
@Data
@Entity
@Table(name = "sdui_capability_snapshot")
@IdClass(CapabilitySnapshotEntity.Key.class)
public class CapabilitySnapshotEntity {

    /** 复合主键：{@code kind + hash}，与内存缓存的键完全一致。 */
    @Id
    @Column(name = "kind", nullable = false, length = 16)
    private String kind;

    @Id
    @Column(name = "hash", nullable = false, length = 80)
    private String hash;

    /** 终端发来的原始字节。复用前必须用它重算 SHA-256 自证，见类注释。 */
    @Column(name = "raw_schema", nullable = false, columnDefinition = "bytea")
    private byte[] rawSchema;

    /** 首次见到这份 Schema 的时间（不代表最后一次被使用）。 */
    @CreationTimestamp
    @Column(name = "captured_at")
    private LocalDateTime capturedAt;

    /** 复合主键。{@code equals} / {@code hashCode} 都必填，否则 Hibernate 无法做标识比较。 */
    public record Key(String kind, String hash) implements Serializable {
        public Key {
            Objects.requireNonNull(kind);
            Objects.requireNonNull(hash);
        }
    }
}
