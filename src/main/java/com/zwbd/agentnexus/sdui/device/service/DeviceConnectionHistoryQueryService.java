package com.zwbd.agentnexus.sdui.device.service;

import com.zwbd.agentnexus.sdui.device.contract.DeviceRuntimeViewPort;
import com.zwbd.agentnexus.sdui.device.contract.DeviceConnectionHistoryStore;
import com.zwbd.agentnexus.sdui.device.contract.OwnedDeviceQuery;
import com.zwbd.agentnexus.sdui.device.model.DeviceProfile;
import com.zwbd.agentnexus.sdui.device.model.DeviceConnectionHistoryView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** Composes tenant-owned device state and persisted connection events into the API query view. */
@Service
@RequiredArgsConstructor
public class DeviceConnectionHistoryQueryService {

    private final OwnedDeviceQuery devices;
    private final DeviceConnectionHistoryStore history;
    private final DeviceRuntimeViewPort runtimeViews;

    public Optional<DeviceConnectionHistoryView> query(String deviceId, int page, int size) {
        Optional<DeviceProfile> ownedDevice = devices.findOwned(deviceId);
        if (ownedDevice.isEmpty()) {
            return Optional.empty();
        }

        DeviceProfile device = ownedDevice.get();
        boolean online = runtimeViews.viewOf(deviceId).online();
        DeviceConnectionHistoryStore.HistoryData data = history.fetch(deviceId, page, size);
        List<DeviceConnectionHistoryView.Event> events = data.events().stream()
                .map(event -> new DeviceConnectionHistoryView.Event(event.eventType(), event.sessionId(),
                        event.ipAddress(), event.disconnectReason(), event.eventAt()))
                .toList();
        Long duration = device.connectedAt() != null && online
                ? Duration.between(device.connectedAt(), LocalDateTime.now()).getSeconds()
                : null;
        DeviceConnectionHistoryView.CurrentSession current = new DeviceConnectionHistoryView.CurrentSession(
                device.connectedAt() == null ? null : device.connectedAt().toString(),
                device.sessionId(), duration);
        DeviceConnectionHistoryView.Stats stats = new DeviceConnectionHistoryView.Stats(
                data.totalConnections(), data.totalDisconnections(), data.disconnectReasons());
        return Optional.of(new DeviceConnectionHistoryView(deviceId, current, stats, events,
                data.page(), data.size(), data.totalEvents()));
    }
}
