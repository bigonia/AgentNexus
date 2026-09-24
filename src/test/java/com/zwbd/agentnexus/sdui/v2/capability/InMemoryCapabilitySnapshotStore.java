package com.zwbd.agentnexus.sdui.v2.capability;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 能力快照存放处的**内存实现**，只用于测试。
 *
 * <p>它没有 {@code @Component}：留在主源码里会让人以为"不落库也能跑"，
 * 而 R25 要的恰恰是**跨重启留存**——那正是内存版做不到的事。</p>
 */
public class InMemoryCapabilitySnapshotStore implements CapabilitySnapshotStore {

    private final Map<String, TerminalSchema> snapshots = new ConcurrentHashMap<>();

    @Override
    public Optional<TerminalSchema> find(SchemaKind kind, String hash) {
        return kind == null || hash == null
                ? Optional.empty()
                : Optional.ofNullable(snapshots.get(key(kind, hash)));
    }

    @Override
    public void save(TerminalSchema schema) {
        if (schema != null && schema.isValid()) {
            snapshots.put(key(schema.kind(), schema.hash()), schema);
        }
    }

    public int size() {
        return snapshots.size();
    }

    private static String key(SchemaKind kind, String hash) {
        return kind.wireName() + "|" + hash;
    }
}
