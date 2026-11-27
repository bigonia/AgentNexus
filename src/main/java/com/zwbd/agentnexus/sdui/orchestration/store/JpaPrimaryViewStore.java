package com.zwbd.agentnexus.sdui.orchestration.store;

import com.zwbd.agentnexus.sdui.orchestration.entity.PrimaryViewSnapshotEntity;
import com.zwbd.agentnexus.sdui.orchestration.repo.PrimaryViewSnapshotRepository;
import com.zwbd.agentnexus.sdui.orchestration.contract.PrimaryViewSnapshotPort;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 主视图快照的 JPA 实现——把"设备此刻屏幕上是什么"从内存搬到库里（R9 / R15）。
 *
 * <h2>为什么落库的收益正好落在"沿用当前"上</h2>
 * <p>内存版在重启后一律为空，于是"沿用当前界面 + 换规则组"（R15）失去重推对象，
 * 表现是"平台重启后换环节，屏幕上什么都不动"。落库之后设备连接进来就能被重推。</p>
 *
 * <h2>租户怎么处理</h2>
 * <p>本表**不是租户表**（只有 {@code deviceId} 一个键，且写入方是设备线程）。归属列
 * {@code user_id} 在**新建行时**由 {@code DeviceTenantScope.ownerOf} 填上——
 * 与 {@code sdui_device.owner_user_id} 的语义一致。读取路径完全不涉及租户，
 * 因此设备线程与 HTTP 线程拿到的是同一份答案。</p>
 */
@Slf4j
@Component
public class JpaPrimaryViewStore implements PrimaryViewSnapshotPort {

    private final PrimaryViewSnapshotRepository repository;
    private final DeviceTenantScope deviceTenant;

    public JpaPrimaryViewStore(PrimaryViewSnapshotRepository repository, DeviceTenantScope deviceTenant) {
        this.repository = repository;
        this.deviceTenant = deviceTenant;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PrimaryViewSnapshotPort.Snapshot> find(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return Optional.empty();
        }
        return repository.findById(deviceId)
                .map(entity -> new PrimaryViewSnapshotPort.Snapshot(
                        new LinkedHashMap<>(entity.getSection()), entity.getSceneId()));
    }

    @Override
    @Transactional
    public void save(String deviceId, Map<String, Object> section, String sceneId) {
        if (deviceId == null || deviceId.isBlank()) {
            return;
        }
        PrimaryViewSnapshotEntity entity = repository.findById(deviceId).orElseGet(() -> {
            PrimaryViewSnapshotEntity created = new PrimaryViewSnapshotEntity();
            created.setDeviceId(deviceId);
            // 归属只在新建时确定：已认领设备的归属不该被一次界面下发改写
            created.setUserId(deviceTenant.ownerOf(deviceId));
            return created;
        });
        entity.setSection(section == null ? new LinkedHashMap<>() : new LinkedHashMap<>(section));
        entity.setSceneId(sceneId);
        repository.save(entity);
        log.debug("主视图快照已留存: device={}, sceneId={}", deviceId, sceneId);
    }

    @Override
    @Transactional
    public void delete(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return;
        }
        int removed = repository.deleteByDeviceId(deviceId);
        if (removed > 0) {
            log.debug("主视图快照已丢弃: device={}", deviceId);
        }
    }
}
