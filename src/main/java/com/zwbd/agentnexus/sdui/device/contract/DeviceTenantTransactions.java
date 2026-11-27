package com.zwbd.agentnexus.sdui.device.contract;
import java.util.function.Supplier;

/** Runs device-owned persistence work inside the correct tenant and transaction boundary. */
public interface DeviceTenantTransactions {
    <T> T execute(String deviceId, Supplier<T> work);

    <T> T executeReadOnly(String deviceId, Supplier<T> work);

    void execute(String deviceId, Runnable work);
}
