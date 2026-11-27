package com.zwbd.agentnexus.sdui.device.service;

import com.zwbd.agentnexus.common.exception.CommonException;
import com.zwbd.agentnexus.sdui.device.contract.DeviceRuntimeViewPort;
import com.zwbd.agentnexus.sdui.device.contract.OwnedDeviceQuery;
import com.zwbd.agentnexus.sdui.device.model.DeviceProfile;
import com.zwbd.agentnexus.sdui.device.model.DeviceTelemetryView;
import com.zwbd.agentnexus.sdui.device.model.DeviceInventoryView;
import com.zwbd.agentnexus.sdui.device.model.DeviceInventoryView.Item;
import com.zwbd.agentnexus.sdui.device.model.DeviceTelemetrySummary;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Builds the tenant-scoped device inventory from persisted identity and live v2 state. */
@Service
@RequiredArgsConstructor
public class DeviceInventoryQueryService {

    private final OwnedDeviceQuery devices;
    private final DeviceTelemetryQueryService telemetry;
    private final DeviceRuntimeViewPort runtimeViews;

    public DeviceInventoryView query(String status,
                                         String registrationStatus,
                                         String board,
                                         String search,
                                         String sortBy,
                                         String sortDir,
                                         int page,
                                         int size) {
        String normalizedSortBy = normalizeSortBy(sortBy);
        String normalizedSortDir = normalizeSortDir(sortDir);
        boolean unclaimed = "UNCLAIMED".equalsIgnoreCase(registrationStatus);
        List<DeviceProfile> owned = unclaimed ? devices.listUnclaimed() : devices.listOwned();
        if (registrationStatus != null && !registrationStatus.isBlank()) {
            owned = owned.stream().filter(device -> registrationStatus.equalsIgnoreCase(
                    device.registrationStatus())).toList();
        }
        if (search != null && !search.isBlank()) {
            String query = search.toLowerCase(Locale.ROOT);
            owned = owned.stream().filter(device ->
                    device.name() != null && device.name().toLowerCase(Locale.ROOT).contains(query)
                            || device.deviceId().toLowerCase(Locale.ROOT).contains(query)).toList();
        }

        java.util.Map<String, DeviceRuntimeViewPort.RuntimeView> runtimeByDevice = new java.util.LinkedHashMap<>();
        for (DeviceProfile device : owned) {
            runtimeByDevice.put(device.deviceId(), runtimeViews.viewOf(device.deviceId()));
        }
        if (unclaimed) {
            owned = owned.stream().filter(device -> runtimeByDevice.get(device.deviceId()).online()).toList();
        }
        // Runtime registry is authoritative for online state; DB status can lag reconnects/restarts.
        if (status != null && !status.isBlank()) {
            owned = owned.stream().filter(device -> status.equalsIgnoreCase(
                    runtimeByDevice.get(device.deviceId()).online() ? "ONLINE" : "OFFLINE")).toList();
        }

        java.util.Map<String, DeviceTelemetryView> latestTelemetry =
                (unclaimed ? java.util.Map.<String, DeviceTelemetryView>of() : telemetry.latestForOwnedDevices(owned.stream()
                        .map(DeviceProfile::deviceId).toList()));
        List<Item> rows = new ArrayList<>();
        for (DeviceProfile device : owned) {
            DeviceRuntimeViewPort.RuntimeView runtime = runtimeByDevice.get(device.deviceId());
            if (board != null && !board.isBlank()
                    && !runtime.board().filter(board::equals).isPresent()) {
                continue;
            }
            DeviceTelemetryView latest = latestTelemetry.get(device.deviceId());
            rows.add(new Item(
                    device.deviceId(),
                    device.name(),
                    runtime.online() ? "ONLINE" : "OFFLINE",
                    device.registrationStatus(),
                    runtime.board().orElse(null),
                    runtime.capabilitySyncState(),
                    string(device.lastSeenAt()),
                    string(device.connectedAt()),
                    device.connectionCount(),
                    string(device.claimedAt()),
                    string(device.createdAt()),
                    summary(latest)));
        }

        Comparator<Item> ordering = switch (normalizedSortBy) {
            case "name" -> Comparator.comparing(Item::name,
                    Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER));
            case "status" -> Comparator.comparing(Item::status);
            case "lastseenat" -> Comparator.comparing(Item::lastSeenAt,
                    Comparator.nullsLast(Comparator.reverseOrder()));
            default -> throw new IllegalStateException("validated sort field was not handled");
        };
        if ("asc".equals(normalizedSortDir)) {
            ordering = ordering.reversed();
        }
        rows.sort(ordering);

        int total = rows.size();
        int normalizedPage = Math.max(page, 0);
        int normalizedSize = Math.min(Math.max(size, 1), 200);
        int start = (int) Math.min((long) normalizedPage * normalizedSize, total);
        int end = (int) Math.min((long) start + normalizedSize, total);
        List<Item> pageItems = List.copyOf(rows.subList(start, end));
        int online = (int) rows.stream().filter(item -> "ONLINE".equals(item.status())).count();
        return new DeviceInventoryView(total, online, total - online,
                normalizedPage, normalizedSize, pageItems);
    }

    private static String normalizeSortBy(String sortBy) {
        String normalized = sortBy == null ? "lastseenat" : sortBy.strip().toLowerCase(Locale.ROOT);
        if (!List.of("name", "status", "lastseenat").contains(normalized)) {
            throw new CommonException("unsupported device sortBy: " + sortBy);
        }
        return normalized;
    }

    private static String normalizeSortDir(String sortDir) {
        String normalized = sortDir == null ? "desc" : sortDir.strip().toLowerCase(Locale.ROOT);
        if (!List.of("asc", "desc").contains(normalized)) {
            throw new CommonException("unsupported device sortDir: " + sortDir);
        }
        return normalized;
    }

    private static String string(java.time.LocalDateTime value) {
        return value == null ? null : value.toString();
    }

    private static DeviceTelemetrySummary summary(DeviceTelemetryView t) {
        if (t == null) return null;
        return new DeviceTelemetrySummary(
                new DeviceTelemetrySummary.Wifi(t.wifiRssi(), t.ip()),
                new DeviceTelemetrySummary.Memory(t.freeHeapInternal(), t.largestHeapInternal(),
                        t.freeHeapDma(), t.largestHeapDma(), t.freeHeapPsram(), t.largestHeapPsram(),
                        t.freeHeapTotal(), t.fragInternalPct(), t.fragDmaPct(), t.fragPsramPct()),
                new DeviceTelemetrySummary.Temperature(t.temperature()),
                new DeviceTelemetrySummary.Power(t.powerSupported(), t.batteryMv(), t.batteryPct(),
                        t.charging(), t.extPowerPresent(), t.extPowerCtrl(), t.extPowerOn()),
                t.uptimeS(), string(t.createdAt()));
    }

}
