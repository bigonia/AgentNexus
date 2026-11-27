package com.zwbd.agentnexus.sdui.v2.display;

import com.zwbd.agentnexus.sdui.orchestration.contract.PrimaryViewSnapshotPort;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 主视图快照的**内存实现**，只用于测试。
 *
 * <h2>为什么它不该出现在生产装配里</h2>
 * <p>它一做就丢，"重启后接着推"这条语义在它手里根本不成立。所以它<b>没有</b>{@code @Component}
 * 注解——生产环境必须注入 JPA 实现（见编排模块的 store）。放在测试源码里而不是主源码里，
 * 是为了让"生产路径上不存在内存版快照"成为一个**编译期事实**，而不是一句注释里的约定。</p>
 */
public class InMemoryPrimaryViewStore implements PrimaryViewSnapshotPort {

    private final Map<String, Snapshot> snapshots = new ConcurrentHashMap<>();

    @Override
    public Optional<Snapshot> find(String deviceId) {
        return deviceId == null ? Optional.empty() : Optional.ofNullable(snapshots.get(deviceId));
    }

    @Override
    public void save(String deviceId, Map<String, Object> section, String sceneId) {
        if (deviceId == null) {
            return;
        }
        snapshots.put(deviceId, new Snapshot(new LinkedHashMap<>(section), sceneId));
    }

    @Override
    public void delete(String deviceId) {
        if (deviceId != null) {
            snapshots.remove(deviceId);
        }
    }

    public int size() {
        return snapshots.size();
    }
}
