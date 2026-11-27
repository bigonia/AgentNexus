package com.zwbd.agentnexus.sdui.orchestration.store;

import com.zwbd.agentnexus.sdui.orchestration.entity.ScreenOwnershipEntity;
import com.zwbd.agentnexus.sdui.orchestration.repo.ScreenOwnershipRepository;
import com.zwbd.agentnexus.sdui.orchestration.contract.ScreenOwnership;
import com.zwbd.agentnexus.sdui.orchestration.contract.ScreenOwnership.Ownership;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/** JPA 实现：屏幕归属按设备单行保存，设备消息线程与 HTTP 请求读取同一事实。 */
@Component
public class JpaScreenOwnershipStore implements ScreenOwnership {

    private final ScreenOwnershipRepository repository;
    private final DeviceTenantScope deviceTenant;

    public JpaScreenOwnershipStore(ScreenOwnershipRepository repository, DeviceTenantScope deviceTenant) {
        this.repository = repository;
        this.deviceTenant = deviceTenant;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Ownership> find(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return Optional.empty();
        }
        return repository.findById(deviceId).map(entity -> new Ownership(
                entity.getBusinessId(), entity.getDeploymentId(), entity.getFlowKey(), entity.getTriggerSource(), entity.getTriggeredAt()));
    }

    @Override
    @Transactional
    public void assign(String deviceId, Ownership ownership) {
        if (deviceId == null || deviceId.isBlank() || ownership == null) {
            return;
        }
        ScreenOwnershipEntity entity = repository.findById(deviceId).orElseGet(() -> {
            ScreenOwnershipEntity created = new ScreenOwnershipEntity();
            created.setDeviceId(deviceId);
            created.setUserId(deviceTenant.ownerOf(deviceId));
            return created;
        });
        entity.setBusinessId(ownership.businessId());
        entity.setDeploymentId(ownership.deploymentId());
        entity.setFlowKey(ownership.flowKey());
        entity.setTriggerSource(ownership.triggerSource());
        entity.setTriggeredAt(ownership.triggeredAt());
        repository.save(entity);
    }

    @Override
    @Transactional
    public void clear(String deviceId) {
        if (deviceId != null && !deviceId.isBlank()) {
            repository.deleteById(deviceId);
        }
    }
}
