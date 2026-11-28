package com.zwbd.agentnexus.sdui.v2.business;

import com.zwbd.agentnexus.sdui.orchestration.contract.InteractionToken;
import com.zwbd.agentnexus.sdui.orchestration.contract.InteractionTokenStore;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 交互 token 存放处的**内存实现**，只用于测试。
 *
 * <p>它没有 {@code @Component}：R25 要的恰恰是**跨重启留存**，而内存版做不到这件事。
 * 留在主源码里会让人以为"不落库也能跑"。放在测试源码里，则"生产路径上不存在内存版 token 表"
 * 是一个编译期事实，而不是注释里的约定。</p>
 *
 * <p>语义必须与 {@code JpaInteractionTokenStore} 逐条对齐——否则测试会在内存版上全绿，
 * 真机上一重启就大面积失效：撤销是标记而非删除、已撤销的 token 仍占用主键、
 * 读取只看有效行。</p>
 */
public class InMemoryInteractionTokenStore implements InteractionTokenStore {

    /** 全部行（含已撤销）——已撤销的也要留着，因为 token 是主键，不能只靠删行。 */
    private final Map<String, InteractionToken> rows = new LinkedHashMap<>();

    @Override
    public synchronized void save(InteractionToken token) {
        if (token == null || token.token() == null || token.token().isBlank()) {
            return;
        }
        rows.put(token.token(), token);
    }

    @Override
    public synchronized boolean exists(String token) {
        return token != null && !token.isBlank() && rows.containsKey(token);
    }

    @Override
    public synchronized Optional<InteractionToken> findLive(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        InteractionToken stored = rows.get(token);
        return stored == null || stored.isRevoked() ? Optional.empty() : Optional.of(stored);
    }

    @Override
    public synchronized Optional<InteractionToken> findLiveReport(String deviceId, String deploymentId, String flowKey) {
        return liveOf(entity -> entity.domain() == InteractionToken.Domain.REPORT
                && deviceId.equals(entity.deviceId()) && deploymentId.equals(entity.deploymentId())
                && flowKey.equals(entity.flowKey())).stream().findFirst();
    }

    @Override
    public synchronized List<String> revokeAllOfDeviceExcept(String deviceId, Collection<String> keep) {
        if (deviceId == null || deviceId.isBlank()) {
            return List.of();
        }
        Set<String> retained = keep == null ? Set.of() : new HashSet<>(keep);
        // 只作用于终端面的两个方向：对外凭据不随配置下发，不能被"配置替换"顺手作废
        return revokeMatching(liveOf(entity -> deviceId.equals(entity.deviceId())
                && entity.domain() != InteractionToken.Domain.EXTERNAL), retained);
    }

    @Override
    public synchronized List<String> revokeAllOfDevice(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return List.of();
        }
        return revokeMatching(liveOf(entity -> deviceId.equals(entity.deviceId())), Set.of());
    }

    @Override
    public synchronized void revoke(String token) {
        if (token == null || token.isBlank()) {
            return;
        }
        InteractionToken stored = rows.get(token);
        if (stored != null && !stored.isRevoked()) {
            rows.put(token, stored.revokedAt(LocalDateTime.now()));
        }
    }

    @Override
    public synchronized List<String> revokeAllOfDeployment(String deploymentId) {
        if (deploymentId == null || deploymentId.isBlank()) {
            return List.of();
        }
        return revokeMatching(liveOf(entity -> deploymentId.equals(entity.deploymentId())), Set.of());
    }

    @Override
    public synchronized List<String> revokeAllOfDeploymentExcept(String deploymentId, Collection<String> keep) {
        if (deploymentId == null || deploymentId.isBlank()) {
            return List.of();
        }
        Set<String> retained = keep == null ? Set.of() : new HashSet<>(keep);
        return revokeMatching(liveOf(entity -> deploymentId.equals(entity.deploymentId())), retained);
    }

    @Override
    public synchronized List<String> revokeExternalOfDeployment(String deploymentId) {
        if (deploymentId == null || deploymentId.isBlank()) {
            return List.of();
        }
        return revokeMatching(liveOf(entity -> deploymentId.equals(entity.deploymentId())
                && entity.domain() == InteractionToken.Domain.EXTERNAL), Set.of());
    }

    @Override
    public synchronized long countLiveOfDevice(String deviceId) {
        return deviceId == null || deviceId.isBlank()
                ? 0L
                : liveOf(entity -> deviceId.equals(entity.deviceId())).size();
    }

    @Override
    public synchronized long countLiveByDomain(InteractionToken.Domain domain) {
        return domain == null ? 0L : liveOf(entity -> entity.domain() == domain).size();
    }

    private List<InteractionToken> liveOf(java.util.function.Predicate<InteractionToken> filter) {
        List<InteractionToken> matched = new ArrayList<>();
        for (InteractionToken entity : rows.values()) {
            if (!entity.isRevoked() && filter.test(entity)) {
                matched.add(entity);
            }
        }
        return matched;
    }

    private List<String> revokeMatching(List<InteractionToken> candidates, Set<String> retained) {
        LocalDateTime now = LocalDateTime.now();
        List<String> revoked = new ArrayList<>();
        for (InteractionToken entity : candidates) {
            if (retained.contains(entity.token())) {
                continue;
            }
            rows.put(entity.token(), entity.revokedAt(now));
            revoked.add(entity.token());
        }
        return revoked;
    }
}
