package com.zwbd.agentnexus.sdui.v2.business;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@link ActiveBusinessSource} 的**内存实现**，只用于测试。
 *
 * <p>它没有 {@code @Component}：生产环境的配置来源只能是"部署记录里固化的那一份"，
 * 内存版会随重启一起消失——恰好是这一层要解决的问题本身。留在主源码里等于给
 * "重启后配置恢复不了"留了一条悄悄通过的路径。</p>
 *
 * <p>{@link #queries()} 是刻意暴露的：它让用例能断言"内存命中时不回落"这条性能/一致性性质，
 * 而不只是断言最终配置对不对。回落本身是数据库查询，每次按键都回落一遍在设计上不成立。</p>
 */
public class InMemoryActiveBusinessSource implements ActiveBusinessSource {

    private final Map<String, BusinessConfig> byDevice = new ConcurrentHashMap<>();
    private final AtomicInteger queries = new AtomicInteger();

    public InMemoryActiveBusinessSource put(String deviceId, BusinessConfig config) {
        if (config == null) {
            byDevice.remove(deviceId);
        } else {
            byDevice.put(deviceId, config);
        }
        return this;
    }

    public int queries() {
        return queries.get();
    }

    @Override
    public Optional<BusinessConfig> activeConfigOf(String deviceId) {
        queries.incrementAndGet();
        return deviceId == null ? Optional.empty() : Optional.ofNullable(byDevice.get(deviceId));
    }
}
