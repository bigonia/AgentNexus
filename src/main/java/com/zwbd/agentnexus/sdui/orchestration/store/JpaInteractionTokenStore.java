package com.zwbd.agentnexus.sdui.orchestration.store;

import com.zwbd.agentnexus.sdui.orchestration.entity.InteractionTokenEntity;
import com.zwbd.agentnexus.sdui.orchestration.repo.InteractionTokenRepository;
import com.zwbd.agentnexus.sdui.orchestration.contract.InteractionToken;
import com.zwbd.agentnexus.sdui.orchestration.contract.InteractionTokenStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 交互 token 的 JPA 实现（R9 / R25）。
 *
 * <h2>这一层存在的意义只有一个：重启后 token 还在</h2>
 * <p>内存版在重启后一律为空，终端手里那些本来有效的 token 全变成"未登记"——
 * 表现是连接正常、上报正常、平台一律丢弃。落库之后，重启只丢"正在跑的那次续接"，
 * 不会丢"token 是什么"。</p>
 *
 * <h2>不做租户过滤</h2>
 * <p>本表是全局表（见实体类注释）。写入方是设备线程（下发业务配置时签发 token），
 * 读取方也是设备线程（终端上报回传 token 时反查）。两边都没有租户可依赖，
 * 因此这里**不能**接入 {@code GlobalContext}——接了会让设备线程一读就空。</p>
 */
@Slf4j
@Component
public class JpaInteractionTokenStore implements InteractionTokenStore {

    private final InteractionTokenRepository repository;

    public JpaInteractionTokenStore(InteractionTokenRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional
    public void save(InteractionToken token) {
        if (token == null || token.token() == null || token.token().isBlank()) {
            return;
        }
        repository.save(toEntity(token));
    }

    @Override
    @Transactional(readOnly = true)
    public boolean exists(String token) {
        return token != null && !token.isBlank() && repository.existsByToken(token);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<InteractionToken> findLive(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        return repository.findByTokenAndRevokedAtIsNull(token).map(JpaInteractionTokenStore::toToken);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<InteractionToken> findLiveReport(String deviceId, String deploymentId, String flowKey) {
        if (deviceId == null || deviceId.isBlank() || deploymentId == null || deploymentId.isBlank()
                || flowKey == null || flowKey.isBlank()) {
            return Optional.empty();
        }
        return repository.findByDeviceIdAndDeploymentIdAndFlowKeyAndDomainAndRevokedAtIsNull(
                deviceId, deploymentId, flowKey, InteractionToken.Domain.REPORT.name())
                .stream().map(JpaInteractionTokenStore::toToken).findFirst();
    }

    @Override
    @Transactional
    public List<String> revokeAllOfDeviceExcept(String deviceId, Collection<String> keep) {
        if (deviceId == null || deviceId.isBlank()) {
            return List.of();
        }
        Set<String> retained = keep == null ? Set.of() : new HashSet<>(keep);
        List<InteractionTokenEntity> terminalSide = repository.findByDeviceIdAndRevokedAtIsNull(deviceId)
                .stream()
                .filter(entity -> !isExternalCredential(entity))
                .toList();
        return revokeMatching(terminalSide, retained);
    }

    @Override
    @Transactional
    public List<String> revokeAllOfDevice(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return List.of();
        }
        return revokeMatching(repository.findByDeviceIdAndRevokedAtIsNull(deviceId), Set.of());
    }

    /**
     * 是否是交给业务使用方的对外凭据。
     *
     * <p>判据是 {@code domain} 而不是 token 前缀：前缀只是给人看的（见 {@code InteractionToken.Domain}），
     * 拿它做业务判断会在某次"改个前缀更好认"的调整后静默失效。</p>
     */
    private static boolean isExternalCredential(InteractionTokenEntity entity) {
        return InteractionToken.Domain.EXTERNAL.name().equals(entity.getDomain());
    }

    @Override
    @Transactional
    public void revoke(String token) {
        if (token == null || token.isBlank()) {
            return;
        }
        repository.findByTokenAndRevokedAtIsNull(token).ifPresent(entity -> {
            entity.setRevokedAt(LocalDateTime.now());
            repository.save(entity);
        });
    }

    @Override
    @Transactional
    public List<String> revokeAllOfDeployment(String deploymentId) {
        if (deploymentId == null || deploymentId.isBlank()) {
            return List.of();
        }
        return revokeMatching(repository.findByDeploymentIdAndRevokedAtIsNull(deploymentId), Set.of());
    }

    @Override
    @Transactional
    public List<String> revokeAllOfDeploymentExcept(String deploymentId, Collection<String> keep) {
        if (deploymentId == null || deploymentId.isBlank()) return List.of();
        Set<String> retained = keep == null ? Set.of() : new HashSet<>(keep);
        List<InteractionTokenEntity> terminalSide = repository.findByDeploymentIdAndRevokedAtIsNull(deploymentId)
                .stream()
                .filter(entity -> !isExternalCredential(entity))
                .toList();
        return revokeMatching(terminalSide, retained);
    }

    @Override
    @Transactional
    public List<String> revokeExternalOfDeployment(String deploymentId) {
        if (deploymentId == null || deploymentId.isBlank()) {
            return List.of();
        }
        List<String> revoked = revokeMatching(repository.findByDeploymentIdAndDomainAndRevokedAtIsNull(
                deploymentId, InteractionToken.Domain.EXTERNAL.name()), Set.of());
        repository.flush();
        return revoked;
    }

    @Override
    @Transactional(readOnly = true)
    public long countLiveOfDevice(String deviceId) {
        return deviceId == null || deviceId.isBlank()
                ? 0L
                : repository.countByDeviceIdAndRevokedAtIsNull(deviceId);
    }

    @Override
    @Transactional(readOnly = true)
    public long countLiveByDomain(InteractionToken.Domain domain) {
        return domain == null ? 0L : repository.countByDomainAndRevokedAtIsNull(domain.name());
    }

    /**
     * 逐行标记撤销，并返回被撤销的 token。
     *
     * <p>没有用批量 {@code update}：批量拿不到"撤销了哪些"的清单，而调用方
     * （{@code BusinessConfigService}）恰恰需要它做日志与断言。单设备有效 token 数有上界，
     * 逐行足够。</p>
     */
    private List<String> revokeMatching(List<InteractionTokenEntity> candidates, Set<String> retained) {
        LocalDateTime now = LocalDateTime.now();
        List<InteractionTokenEntity> stale = candidates.stream()
                .filter(entity -> !retained.contains(entity.getToken()))
                .toList();
        stale.forEach(entity -> entity.setRevokedAt(now));
        repository.saveAll(stale);
        if (!stale.isEmpty()) {
            log.debug("撤销交互 token {} 枚", stale.size());
        }
        return stale.stream().map(InteractionTokenEntity::getToken).toList();
    }

    private static InteractionToken toToken(InteractionTokenEntity entity) {
        return new InteractionToken(
                InteractionToken.Domain.of(entity.getDomain()),
                entity.getToken(),
                entity.getDeviceId(),
                entity.getTriggerId(),
                entity.getDeploymentId(),
                entity.getFlowKey(),
                entity.getIssuedAt(),
                entity.getRevokedAt());
    }

    private static InteractionTokenEntity toEntity(InteractionToken token) {
        InteractionTokenEntity entity = new InteractionTokenEntity();
        entity.setToken(token.token());
        entity.setDomain(token.domain() == null ? null : token.domain().name());
        entity.setDeviceId(token.deviceId());
        entity.setTriggerId(token.triggerId());
        entity.setDeploymentId(token.deploymentId());
        entity.setFlowKey(token.flowKey());
        entity.setIssuedAt(token.issuedAt() == null ? LocalDateTime.now() : token.issuedAt());
        entity.setRevokedAt(token.revokedAt());
        return entity;
    }
}
