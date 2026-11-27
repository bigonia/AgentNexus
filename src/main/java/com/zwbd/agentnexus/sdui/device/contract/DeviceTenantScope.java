package com.zwbd.agentnexus.sdui.device.contract;
import java.util.function.Supplier;

/** Installs the authoritative owning tenant while work for a device is performed. */
public interface DeviceTenantScope {
    String ownerOf(String deviceId);

    <T> T callWith(String deviceId, Supplier<T> action);

    void runWith(String deviceId, Runnable action);
}
