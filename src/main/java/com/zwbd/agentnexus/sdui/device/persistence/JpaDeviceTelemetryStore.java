package com.zwbd.agentnexus.sdui.device.persistence;

import com.zwbd.agentnexus.sdui.device.contract.DeviceTelemetryStore;
import com.zwbd.agentnexus.sdui.device.model.DeviceTelemetryPage;
import com.zwbd.agentnexus.sdui.device.model.DeviceTelemetryView;
import com.zwbd.agentnexus.sdui.device.model.TelemetryBucket;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

@Repository
@RequiredArgsConstructor
public class JpaDeviceTelemetryStore implements DeviceTelemetryStore {

    private final SduiDeviceTelemetryRepository repository;

    @Override
    @Transactional(readOnly = true)
    public DeviceTelemetryPage page(String deviceId, int page, int size) {
        Page<DeviceTelemetryView> result = repository.findByDeviceIdOrderByCreatedAtDesc(
                        deviceId, PageRequest.of(page, size)).map(JpaDeviceTelemetryStore::toView);
        return new DeviceTelemetryPage(result.getContent(), result.getNumber(), result.getSize(),
                result.getTotalElements(), result.getTotalPages(), result.isFirst(), result.isLast(), result.isEmpty());
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<DeviceTelemetryView> latest(String deviceId) {
        return Optional.ofNullable(repository.findFirstByDeviceIdOrderByCreatedAtDesc(deviceId))
                .map(JpaDeviceTelemetryStore::toView);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, DeviceTelemetryView> latestForDevices(Collection<String> deviceIds) {
        if (deviceIds == null || deviceIds.isEmpty()) return Map.of();
        return repository.findLatestByDeviceIds(List.copyOf(deviceIds)).stream()
                .map(JpaDeviceTelemetryStore::toView)
                .collect(Collectors.toMap(DeviceTelemetryView::deviceId, Function.identity()));
    }

    @Override
    @Transactional(readOnly = true)
    public List<TelemetryBucket> aggregate(String deviceId, LocalDateTime start,
                                          LocalDateTime end, int bucketSeconds) {
        return repository.aggregateByBucket(deviceId, start, end, bucketSeconds).stream()
                .map(JpaDeviceTelemetryStore::toBucket).toList();
    }

    @Override
    @Transactional
    public void deleteForDevice(String deviceId) {
        repository.deleteByDeviceId(deviceId);
    }

    @Override
    @Transactional
    public long deleteBefore(LocalDateTime cutoff) {
        return repository.deleteByCreatedAtBefore(cutoff);
    }

    private static DeviceTelemetryView toView(SduiDeviceTelemetry sample) {
        return new DeviceTelemetryView(sample.getId(), sample.getDeviceId(), sample.getWifiRssi(), sample.getIp(),
                sample.getTemperature(), sample.getFreeHeapInternal(), sample.getLargestHeapInternal(),
                sample.getFreeHeapDma(), sample.getLargestHeapDma(), sample.getFreeHeapPsram(),
                sample.getLargestHeapPsram(), sample.getFreeHeapTotal(), sample.getFragInternalPct(),
                sample.getFragDmaPct(), sample.getFragPsramPct(), sample.getUptimeS(), sample.getPowerSupported(),
                sample.getBatteryMv(), sample.getBatteryPct(), sample.getCharging(), sample.getExtPowerPresent(),
                sample.getExtPowerCtrl(), sample.getExtPowerOn(), sample.getCreatedAt());
    }

    private static TelemetryBucket toBucket(TelemetryBucketProjection row) {
        return new TelemetryBucket(row.getBucket() == null ? null
                : LocalDateTime.ofInstant(row.getBucket(), ZoneId.systemDefault()),
                row.getAvgRssi(), row.getMinRssi(), row.getMaxRssi(), row.getAvgTemp(), row.getMinTemp(),
                row.getMaxTemp(), row.getAvgHeapInt(), row.getMinHeapInt(), row.getMaxHeapInt(),
                row.getAvgHeapTotal(), row.getAvgHeapDma(), row.getAvgFragInt(), row.getMinFragInt(),
                row.getMaxFragInt(), row.getAvgFragDma(), row.getAvgBat(), row.getMinBat(),
                row.getMaxBat(), row.getAvgBatMv());
    }
}
