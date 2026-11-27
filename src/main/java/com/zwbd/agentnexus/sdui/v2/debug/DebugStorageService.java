package com.zwbd.agentnexus.sdui.v2.debug;

import com.zwbd.agentnexus.sdui.resource.device.DeviceResourceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;

/** Destructive SD recovery is separate from inventory and normal resource consumption. */
@Service
@RequiredArgsConstructor
public class DebugStorageService {
    private final DeviceResourceService resources;
    private final PlatformRequestDispatcher dispatcher;

    // Called inside the serialized, owner-scoped device operation after catalog validation.
    PlatformRequestDispatcher.Result format(String deviceId, DebugOperationCatalog.Definition definition,
                                            Map<String, Object> params) {
        resources.assertOwnedDevice(deviceId);
        // A failed/timeout response can still mean the device erased data: never reuse the old inventory.
        resources.markSnapshotInvalid(deviceId, "format_requested");
        return dispatcher.dispatchOperation(deviceId, definition, params);
    }
}
