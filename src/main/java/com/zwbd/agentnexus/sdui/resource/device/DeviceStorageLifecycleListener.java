package com.zwbd.agentnexus.sdui.resource.device;

import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent;
import com.zwbd.agentnexus.sdui.v2.session.DeviceDisconnectedEvent;
import com.zwbd.agentnexus.sdui.v2.session.DeviceRuntimeReadyEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Enter the owner scope before invoking transactional snapshot invalidation through its proxy. */
@Component
@RequiredArgsConstructor
public class DeviceStorageLifecycleListener {
    private final DeviceResourceService resources;
    private final DeviceTenantScope tenantScope;

    @EventListener
    public void disconnected(DeviceDisconnectedEvent event) {
        invalidate(event.deviceId(), "connection_changed");
    }

    @EventListener
    public void takenOver(DeviceConnectionTakenOverEvent event) {
        invalidate(event.deviceId(), "connection_changed");
    }

    @EventListener
    public void ready(DeviceRuntimeReadyEvent event) {
        invalidate(event.deviceId(), "reconciliation_required");
    }

    private void invalidate(String deviceId, String reason) {
        tenantScope.runWith(deviceId, () -> resources.markSnapshotInvalid(deviceId, reason));
    }
}
