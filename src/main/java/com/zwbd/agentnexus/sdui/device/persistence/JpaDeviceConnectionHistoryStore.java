package com.zwbd.agentnexus.sdui.device.persistence;

import com.zwbd.agentnexus.sdui.device.contract.DeviceConnectionHistoryStore;
import com.zwbd.agentnexus.sdui.device.persistence.DeviceConnectionLog;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read-side query for connection event history and aggregate counts. */
@Repository
@RequiredArgsConstructor
public class JpaDeviceConnectionHistoryStore implements DeviceConnectionHistoryStore {

    private final DeviceConnectionLogRepository logs;

    public DeviceConnectionHistoryStore.HistoryData fetch(String deviceId, int page, int size) {
        int normalizedPage = Math.max(page, 0);
        int normalizedSize = Math.min(Math.max(size, 1), 100);
        Page<DeviceConnectionLog> result = logs.findByDeviceIdOrderByEventAtDesc(deviceId,
                PageRequest.of(normalizedPage, normalizedSize));
        List<Event> events = result.getContent().stream()
                .map(log -> new DeviceConnectionHistoryStore.Event(log.getEventType(), log.getSessionId(), log.getIpAddress(),
                        log.getDisconnectReason(), log.getEventAt() == null ? null : log.getEventAt().toString()))
                .toList();

        Map<String, Long> reasons = new LinkedHashMap<>();
        for (DeviceConnectionLogRepository.DisconnectReasonCount count : logs.countDisconnectReasonsByDeviceId(deviceId)) {
            reasons.put(count.getDisconnectReason(), count.getEventCount());
        }
        return new DeviceConnectionHistoryStore.HistoryData(events,
                Math.toIntExact(logs.countByDeviceIdAndEventType(deviceId, "CONNECTED")),
                Math.toIntExact(logs.countByDeviceIdAndEventType(deviceId, "DISCONNECTED")),
                reasons, Math.toIntExact(result.getTotalElements()), normalizedPage, normalizedSize);
    }
}
