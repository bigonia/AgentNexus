package com.zwbd.agentnexus.sdui.capability.persistence;

import com.zwbd.agentnexus.sdui.capability.contract.CapabilitySnapshotPort;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * 能力快照的 JPA 实现（R25）——让"设备离线时仍可配置与预检"在平台重启后依然成立。
 *
 * <h2>为什么存的是 {@code byte[]} 而不是 JSON</h2>
 * <p>指南 §3.1 的复用条件是"**缓存字节**重新计算的 SHA-256 与 hello 中的 hash 一致"。
 * 也就是说 hash 的权威定义是**终端发来的那份字节**。把原始字节丢掉、只存平台自己序列化的 JSON，
 * 重启后算出的 hash 几乎必然与终端声明的不同（键序、空白、数字写法都会影响哈希），
 * 于是缓存**看上去存住了，实际一次也命不中**——这是最坏的一种失败：它不报错。</p>
 *
 * <h2>为什么可以不做租户过滤</h2>
 * <p>本表内容寻址（{@code kind + hash}）：同一份 Schema 无论被哪台设备、哪个租户上报，
 * 字节完全一样。它描述"这种终端固件支持什么"，不是"谁的数据"。加租户列只会让设备线程
 * （无租户）读不到它，却不增加任何隔离。</p>
 */
@Slf4j
@Component
public class JpaCapabilitySnapshotStore implements CapabilitySnapshotPort {

    private final CapabilitySnapshotRepository repository;

    public JpaCapabilitySnapshotStore(CapabilitySnapshotRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Snapshot> find(String kind, String hash) {
        if (kind == null || hash == null || hash.isBlank()) {
            return Optional.empty();
        }
        return repository.findById(new CapabilitySnapshotEntity.Key(kind, hash))
                .map(entity -> new Snapshot(entity.getKind(), entity.getHash(), entity.getRawSchema()));
    }

    @Override
    @Transactional
    public void save(Snapshot snapshot) {
        if (snapshot == null || snapshot.kind() == null || snapshot.hash() == null
                || snapshot.hash().isBlank() || snapshot.raw() == null || snapshot.raw().length == 0) {
            return;
        }
        // 同一 (kind, hash) 重复写入是常态（同固件的第二台设备上报同一份 Schema），
        // 直接覆盖即可：内容寻址意味着"同键必同值"，不需要比对或跳过。
        CapabilitySnapshotEntity entity = new CapabilitySnapshotEntity();
        entity.setKind(snapshot.kind());
        entity.setHash(snapshot.hash());
        entity.setRawSchema(snapshot.raw());
        repository.save(entity);
        log.debug("能力快照已留存: kind={}, hash={}, bytes={}",
                snapshot.kind(), snapshot.hash(), snapshot.raw().length);
    }
}
