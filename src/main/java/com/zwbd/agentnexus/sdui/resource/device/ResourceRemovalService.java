package com.zwbd.agentnexus.sdui.resource.device;

import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.resource.device.DeviceResourceService.DeviceResourcesView;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import com.zwbd.agentnexus.sdui.v2.resource.SdInventoryReconciler;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

@Service
@RequiredArgsConstructor
public class ResourceRemovalService {
    private final DeviceResourceService resources;
    private final SdOperationQueue queue;
    private final PlatformRequestService requests;
    private final CapabilityRegistryV2 capabilities;
    private final DeviceConnectionRegistry connections;
    private final DeviceTenantScope tenantScope;
    private final SdInventoryReconciler reconciler;

    public CompletableFuture<RemovalResult> remove(String deviceId, String sha256, long timeoutMs) {
        resources.assertOwnedDevice(deviceId);
        String owner = com.zwbd.agentnexus.common.web.GlobalContext.getUserId();
        return queue.submit(deviceId, () -> tenantScope.callWith(deviceId, () -> {
            if (!owner.equals(com.zwbd.agentnexus.common.web.GlobalContext.getUserId()))
                throw new IllegalStateException("设备归属已变化");
            return removeOnDevice(deviceId, sha256, timeoutMs);
        }));
    }

    private CompletableFuture<RemovalResult> removeOnDevice(String deviceId, String sha256, long timeoutMs) {
        resources.assertOwnedDevice(deviceId);
        if (sha256 == null || !sha256.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("invalid sha256");
        tenantScope.runWith(deviceId, () -> resources.assertResourceRemovable(deviceId, sha256));
        CapabilitySchemaV2 schema = capabilities.schemaFor(deviceId).orElse(null);
        if (schema == null || schema.action(V2Names.RESOURCE_REMOVE) == null
                || !schema.action(V2Names.RESOURCE_REMOVE).usableInRequest()) {
            return CompletableFuture.completedFuture(new RemovalResult(false, ProtocolErrors.UNSUPPORTED, false));
        }
        if (!connections.isOnline(deviceId)) {
            return CompletableFuture.completedFuture(new RemovalResult(false, ProtocolErrors.NOT_CONNECTED, false));
        }
        return requests.send(deviceId, V2Names.RESOURCE_REMOVE, Map.of("sha256", sha256), timeoutMs)
                .thenCompose(outcome -> {
                    if (!outcome.ok()) return CompletableFuture.completedFuture(
                            new RemovalResult(false, outcome.error(), false));
                    tenantScope.runWith(deviceId, () -> resources.markSnapshotInvalid(deviceId, "resource_removed_reconcile_required"));
                    return reconciler.reconcile(deviceId).thenApply(scan -> {
                        if (!scan.complete()) return new RemovalResult(false,
                                scan.reason() == null ? "remove_state_unknown" : scan.reason(), false);
                        boolean remains = scan.snapshot().items().stream().anyMatch(item -> sha256.equals(item.sha256()));
                        return remains ? new RemovalResult(false, "resource_still_present", true)
                                : new RemovalResult(true, null, true);
                    });
                });
    }

    public record RemovalResult(boolean removed, String error, boolean reconciled) {}
}
