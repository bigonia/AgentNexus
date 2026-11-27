package com.zwbd.agentnexus.sdui.v2;

import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;

/** Runs orchestration callbacks on the same per-device lane as terminal interaction reports. */
@Component
public class V2DeviceWorkAdapter implements FlowRuntimePorts.DeviceWork {

    private final DeviceTaskExecutor tasks;
    private final DeviceTenantScope tenantScope;
    private final ConcurrentMap<String, AtomicLong> generations = new ConcurrentHashMap<>();

    public V2DeviceWorkAdapter(DeviceTaskExecutor tasks, DeviceTenantScope tenantScope) {
        this.tasks = tasks;
        this.tenantScope = tenantScope;
    }

    @Override
    public long advanceGeneration(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) return -1L;
        return generations.computeIfAbsent(deviceId, ignored -> new AtomicLong()).incrementAndGet();
    }

    @Override
    public boolean isCurrentGeneration(String deviceId, long generation) {
        AtomicLong current = generations.get(deviceId);
        return current != null && current.get() == generation;
    }

    @Override
    public boolean execute(String deviceId, String task, Runnable action) {
        return tasks.execute(deviceId, task,
                () -> tenantScope.runWith(deviceId, action));
    }
}
