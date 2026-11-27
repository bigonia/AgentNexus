package com.zwbd.agentnexus.sdui.v2.device;

import com.zwbd.agentnexus.sdui.device.contract.DeviceRuntimePort;
import com.zwbd.agentnexus.sdui.device.contract.DeviceForgottenEvent;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.v2.display.V2SystemViews;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.capability.SchemaStreamAssembler;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.system.SystemCommandService;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceSender;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** Adapts device-management lifecycle operations to the active v2 runtime. */
@Slf4j
@Component
@RequiredArgsConstructor
public class V2DeviceRuntimeAdapter implements DeviceRuntimePort {

    private final BusinessConfigService businessConfigs;
    private final PrimaryViewPublisher primaryViewPublisher;
    private final DeviceConnectionRegistry connections;
    private final CapabilityRegistryV2 capabilities;
    private final SchemaStreamAssembler schemaStreams;
    private final SystemCommandService systemCommands;
    private final DeviceSender sender;

    @Override
    public void onClaimed(String deviceId) {
        try {
            capabilities.persistClaimedSchemas(deviceId);
        } catch (RuntimeException e) {
            log.warn("认领成功后能力关联保存失败: device={}, error={}", deviceId, e.getMessage());
        }
        try {
            primaryViewPublisher.publishSection(deviceId, V2SystemViews.claimedSuccess());
        } catch (RuntimeException e) {
            log.warn("认领成功视图下发异常: device={}, error={}", deviceId, e.getMessage());
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @org.springframework.transaction.annotation.Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void onDeviceForgotten(DeviceForgottenEvent event) {
        String deviceId = event.deviceId();
        try {
            businessConfigs.forget(deviceId);
        } catch (RuntimeException e) {
            log.error("设备数据库解绑已提交，但清理运行时业务状态失败: device={}", deviceId, e);
        } finally {
            capabilities.forgetDevice(deviceId);
            schemaStreams.clear(deviceId);
            systemCommands.forgetDevice(deviceId);
            sender.forgetDevice(deviceId);
            connections.disconnect(deviceId);
        }
    }
}
