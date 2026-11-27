package com.zwbd.agentnexus.sdui.resource.device;

import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.device.contract.OwnedDeviceQuery;
import com.zwbd.agentnexus.sdui.resource.catalog.persistence.SduiResourceEntity;
import com.zwbd.agentnexus.sdui.resource.catalog.persistence.SduiResourceRepository;
import com.zwbd.agentnexus.sdui.resource.device.persistence.SduiDeviceStorageEntity;
import com.zwbd.agentnexus.sdui.resource.device.persistence.SduiDeviceStorageRepository;
import com.zwbd.agentnexus.sdui.resource.sync.persistence.ResourceSyncJobRepository;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class DeviceResourceService {
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private final OwnedDeviceQuery devices;
    private final SduiResourceRepository resources;
    private final SduiDeviceStorageRepository storage;
    private final ResourceSyncJobRepository jobs;
    private final DeviceConnectionRegistry connections;
    private final DeviceTenantScope tenantScope;

    @Transactional
    public Optional<SyncTarget> syncTarget(String deviceId, String resourceId) {
        requireOwnedDevice(deviceId);
        return resources.findByIdForUpdate(resourceId).map(resource -> new SyncTarget(deviceId, resource.getId(),
                resource.getType(), resource.getSha256(), resource.getSize()));
    }

    @Transactional(readOnly = true)
    public DeviceResourcesView snapshot(String deviceId) {
        requireOwnedDevice(deviceId);
        boolean online = connections.isOnline(deviceId);
        long generation = connections.currentGeneration(deviceId);
        SduiDeviceStorageEntity stored = storage.findFirstByDeviceId(deviceId).orElse(null);
        boolean current = online && stored != null && stored.isValid()
                && stored.getConnectionGeneration() == generation;
        String reason = !online ? "offline" : stored == null ? "not_refreshed"
                : !stored.isValid() ? stored.getLastError() == null ? "snapshot_invalid" : stored.getLastError()
                : stored.getConnectionGeneration() != generation ? "connection_changed" : null;
        boolean supported = stored != null && stored.isSupported();
        Map<String, SduiResourceEntity> byHash = stored == null || stored.getInventoryItems().isEmpty()
                ? Map.of()
                : resources.findAllBySha256In(stored.getInventoryItems().stream()
                        .map(item -> String.valueOf(item.get("sha256"))).toList()).stream()
                        .collect(Collectors.toMap(SduiResourceEntity::getSha256, item -> item));
        List<ObservedResourceView> items = stored == null ? List.of() : stored.getInventoryItems().stream()
                .map(item -> toView(item, byHash.get(String.valueOf(item.get("sha256"))))).toList();
        return new DeviceResourcesView(deviceId, online, supported,
                stored == null ? "unknown" : stored.getState(), stored == null ? null : stored.getCapacityBytes(),
                stored == null ? null : stored.getFreeBytes(), stored == null ? Map.of() : Map.copyOf(stored.getLimits()),
                stored == null ? null : stored.getInventoryGeneration(),
                stored == null ? null : stored.getPendingTransfer(), stored != null && stored.isPendingTransferKnown(),
                stored == null ? null : stored.getVerifiedAt(),
                current, reason, stored == null ? 0 : stored.getObservationRevision(), items);
    }

    @Transactional(readOnly = true)
    public void assertResourceRemovable(String deviceId, String sha256) {
        requireOwnedDevice(deviceId);
        if (!SHA256.matcher(sha256).matches()) throw new IllegalArgumentException("invalid sha256");
        DeviceResourcesView snapshot = snapshot(deviceId);
        if (!snapshot.snapshotValid()) throw new IllegalStateException("resource_snapshot_unavailable");
        if (snapshot.items().stream().noneMatch(item -> sha256.equals(item.sha256()))) {
            throw new IllegalArgumentException("resource not found on device");
        }
    }

    /** Atomically publishes a fully assembled, single-generation storage and inventory observation. */
    @Transactional
    public void publishReconciledStorage(String deviceId, long connectionGeneration, StorageObservation observation) {
        requireOwnedDevice(deviceId);
        validateObservation(observation);
        lockStorageDevice(deviceId);
        if (!connections.isCurrent(deviceId, connectionGeneration)) {
            throw new IllegalStateException("connection changed while reconciling SD inventory");
        }
        SduiDeviceStorageEntity entity = storage.findFirstByDeviceId(deviceId).orElseGet(() -> {
            SduiDeviceStorageEntity created = new SduiDeviceStorageEntity();
            created.setStorageId(UUID.randomUUID().toString());
            created.setDeviceId(deviceId);
            created.setObservationRevision(0);
            return created;
        });
        if (entity.getConnectionGeneration() != connectionGeneration) {
            entity.setValid(false);
            entity.setLastError("connection_changed");
        }
        entity.setState(observation.state());
        entity.setSupported(observation.supported());
        entity.setLimits(Map.copyOf(observation.limits()));
        entity.setCapacityBytes(observation.capacityBytes());
        entity.setFreeBytes(observation.freeBytes());
        entity.setInventoryGeneration(observation.generation());
        entity.setInventoryItems(observation.items().stream().map(item -> Map.<String, Object>of(
                "sha256", item.sha256(), "type", item.type(), "size", item.size())).toList());
        entity.setPendingTransfer(observation.pendingTransfer() == null ? null : Map.copyOf(observation.pendingTransfer()));
        entity.setPendingTransferKnown(observation.pendingTransferKnown());
        entity.setConnectionGeneration(connectionGeneration);
        entity.setObservationRevision(entity.getObservationRevision() + 1);
        entity.setVerifiedAt(LocalDateTime.now());
        entity.setValid(observation.supported() && "ready".equals(observation.state()));
        entity.setLastError(entity.isValid() ? null : "storage_" + observation.state());
        storage.save(entity);
    }

    /** Updates status without replacing a previously complete inventory. */
    @Transactional
    public void recordStorageStatus(String deviceId, long connectionGeneration, StorageObservation status) {
        requireOwnedDevice(deviceId);
        validateStatus(status);
        lockStorageDevice(deviceId);
        if (!connections.isCurrent(deviceId, connectionGeneration))
            throw new IllegalStateException("connection changed while recording SD status");
        SduiDeviceStorageEntity entity = storage.findFirstByDeviceId(deviceId).orElseGet(() -> {
            SduiDeviceStorageEntity created = new SduiDeviceStorageEntity();
            created.setStorageId(UUID.randomUUID().toString());
            created.setDeviceId(deviceId);
            created.setObservationRevision(0);
            created.setInventoryItems(List.of());
            return created;
        });
        if (entity.getConnectionGeneration() != connectionGeneration) {
            entity.setValid(false);
            entity.setLastError("connection_changed");
        }
        if (entity.getInventoryGeneration() != null && entity.getInventoryGeneration() != status.generation()) {
            entity.setValid(false);
            entity.setLastError("inventory_changed");
        }
        entity.setState(status.state());
        entity.setSupported(status.supported());
        entity.setLimits(Map.copyOf(status.limits()));
        entity.setCapacityBytes(status.capacityBytes());
        entity.setFreeBytes(status.freeBytes());
        if (status.pendingTransferKnown()) {
            entity.setPendingTransfer(status.pendingTransfer() == null ? null : Map.copyOf(status.pendingTransfer()));
            entity.setPendingTransferKnown(true);
        } else {
            entity.setPendingTransfer(null);
            entity.setPendingTransferKnown(false);
        }
        entity.setConnectionGeneration(connectionGeneration);
        entity.setObservationRevision(entity.getObservationRevision() + 1);
        entity.setLastError("ready".equals(status.state()) ? entity.getLastError() : "storage_" + status.state());
        if (!"ready".equals(status.state())) entity.setValid(false);
        storage.save(entity);
    }

    @Transactional
    public void markSnapshotInvalid(String deviceId, String reason) {
        if (storage.lockOwnedDevice(deviceId, com.zwbd.agentnexus.common.web.GlobalContext.getUserId()).isEmpty()) return;
        SduiDeviceStorageEntity entity = storage.findFirstByDeviceId(deviceId).orElse(null);
        if (entity == null) return;
        entity.setValid(false);
        entity.setLastError(reason == null || reason.isBlank() ? "snapshot_invalid"
                : reason.substring(0, Math.min(reason.length(), 256)));
        storage.save(entity);
    }

    private void lockStorageDevice(String deviceId) {
        if (storage.lockOwnedDevice(deviceId, com.zwbd.agentnexus.common.web.GlobalContext.getUserId()).isEmpty())
            throw new IllegalArgumentException("device not found or ownership changed");
    }

    private void requireOwnedDevice(String deviceId) {
        if (devices.findOwned(deviceId).isEmpty()) throw new IllegalArgumentException("device not found");
    }

    public void assertOwnedDevice(String deviceId) {
        requireOwnedDevice(deviceId);
    }

    private static ObservedResourceView toView(Map<String, Object> item, SduiResourceEntity resource) {
        String hash = String.valueOf(item.get("sha256"));
        String type = String.valueOf(item.get("type"));
        long size = item.get("size") instanceof Number value ? value.longValue() : -1;
        boolean recognized = resource != null;
        boolean mismatch = recognized && (!resource.getType().equals(type) || resource.getSize() != size);
        return new ObservedResourceView(hash, type, size, recognized,
                resource == null ? null : resource.getId(), resource == null ? null : resource.getTitle(),
                resource == null ? null : resource.getArtist(), resource == null ? List.of() : List.copyOf(resource.getTags()),
                resource == null ? Map.of() : Map.copyOf(resource.getTechnicalMetadata()), mismatch);
    }

    private static void validateStatus(StorageObservation observation) {
        if (observation == null || !List.of("starting", "recovering", "ready", "unavailable").contains(observation.state())
                || observation.limits() == null || observation.capacityBytes() < 0 || observation.freeBytes() < 0
                || observation.freeBytes() > observation.capacityBytes()
                || observation.generation() < 0 || observation.generation() > 0xffff_ffffL) {
            throw new IllegalArgumentException("invalid SD storage status");
        }
    }

    private static void validateObservation(StorageObservation observation) {
        validateStatus(observation);
        if (observation.items() == null || observation.items().size() > 128) {
            throw new IllegalArgumentException("inventory exceeds 128 resources");
        }
        Object maxResourceBytes = observation.limits().get("max_resource_bytes");
        Object maxChunkBytes = observation.limits().get("max_chunk_bytes");
        if (maxResourceBytes instanceof Number maxBytes && maxBytes.longValue() < 64) {
            throw new IllegalArgumentException("invalid terminal max_resource_bytes");
        }
        if (maxChunkBytes instanceof Number maxChunk && (maxChunk.longValue() < 1 || maxChunk.longValue() > 4096)) {
            throw new IllegalArgumentException("invalid terminal max_chunk_bytes");
        }
        java.util.Set<String> hashes = new java.util.HashSet<>();
        for (InventoryItem item : observation.items()) {
            if (item == null || item.sha256() == null || !SHA256.matcher(item.sha256()).matches()
                    || !hashes.add(item.sha256())
                    || (item.type() == null || !item.type().matches("[a-z][a-z0-9_]{0,31}"))
                    || item.size() < 64 || item.size() > 8L * 1024 * 1024
                    || maxResourceBytes instanceof Number limit && item.size() > limit.longValue()) {
                throw new IllegalArgumentException("invalid or duplicate SD inventory item");
            }
        }
        if (observation.pendingTransfer() != null) {
            Map<String, Object> pending = observation.pendingTransfer();
            Object hash = pending.get("sha256"), type = pending.get("type"), size = pending.get("size"), offset = pending.get("safe_offset");
            if (!(hash instanceof String h) || !SHA256.matcher(h).matches()
                    || !(type instanceof String t) || !t.matches("[a-z][a-z0-9_]{0,31}")
                    || !(size instanceof Number sizeNumber) || sizeNumber.longValue() < 64
                    || sizeNumber.longValue() > 8L * 1024 * 1024
                    || !(offset instanceof Number offsetNumber) || offsetNumber.longValue() < 0
                    || offsetNumber.longValue() > sizeNumber.longValue()) {
                throw new IllegalArgumentException("invalid pending_transfer state");
            }
        }
    }

    public record SyncTarget(String deviceId, String resourceId, String type, String sha256, long size) {}
    public record InventoryItem(String sha256, String type, long size) {}
    public record StorageObservation(String state, boolean supported, Map<String, Object> limits,
                                     long capacityBytes, long freeBytes, long generation,
                                     Map<String, Object> pendingTransfer, boolean pendingTransferKnown,
                                     List<InventoryItem> items) {}
    public record ObservedResourceView(String sha256, String type, long size, boolean recognized,
                                      String resourceId, String title, String artist, List<String> tags,
                                      Map<String, Object> technicalMetadata, boolean metadataMismatch) {}
    public record DeviceResourcesView(String deviceId, boolean online, boolean supported,
                                      String storageState, Long capacityBytes, Long freeBytes, Map<String, Object> limits,
                                      Long inventoryGeneration, Map<String, Object> pendingTransfer,
                                      boolean pendingTransferKnown, LocalDateTime observedAt,
                                      boolean snapshotValid, String reason,
                                      long observationRevision, List<ObservedResourceView> items) {}
}
