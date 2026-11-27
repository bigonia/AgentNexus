package com.zwbd.agentnexus.sdui.resource.device;

import com.zwbd.agentnexus.sdui.v2.resource.SdInventoryReconciler;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.session.DeviceRuntimeReadyEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Component
@RequiredArgsConstructor
public class SdInventorySchedule {
    private final DeviceConnectionRegistry connections;
    private final SdInventoryReconciler reconciler;
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();

    @Scheduled(fixedDelayString = "${sdui.resources.reconcile-interval-ms:60000}")
    public void reconcileOnlineDevices() {
        connections.onlineDeviceIds().forEach(this::schedule);
    }

    @EventListener
    public void onRuntimeReady(DeviceRuntimeReadyEvent event) { schedule(event.deviceId()); }

    private void schedule(String deviceId) {
        if (!connections.isOnline(deviceId) || !inFlight.add(deviceId)) return;
        reconciler.reconcile(deviceId).whenComplete((result, error) -> {
            inFlight.remove(deviceId);
            if (error != null || result == null || !result.complete()) {
                log.debug("周期SD资源对账未完成: device={}, reason={}", deviceId,
                        error == null ? result == null ? "unknown" : result.reason() : error.getMessage());
            }
        });
    }
}
