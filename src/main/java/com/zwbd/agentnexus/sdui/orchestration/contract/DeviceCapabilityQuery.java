package com.zwbd.agentnexus.sdui.orchestration.contract;

import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilities;
import java.util.Optional;

/** Read-only query for the capability snapshot known for a device. */
public interface DeviceCapabilityQuery {
    Optional<DeviceCapabilities> capabilitiesOf(String deviceId);
}
