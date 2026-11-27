package com.zwbd.agentnexus.sdui.v2.resource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.resource.device.DeviceResourceService;
import com.zwbd.agentnexus.sdui.resource.device.DeviceResourceService.DeviceResourcesView;
import com.zwbd.agentnexus.sdui.resource.device.DeviceResourceService.InventoryItem;
import com.zwbd.agentnexus.sdui.resource.device.DeviceResourceService.StorageObservation;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** Collects a complete generation-consistent inventory before publishing a device snapshot. */
@Slf4j
@Service
@RequiredArgsConstructor
public class SdInventoryReconciler {
    private static final int PAGE_SIZE = 8;
    private static final int MAX_GENERATION_RESCANS = 3;
    private final SdCommandService commands;
    private final DeviceResourceService resources;
    private final DeviceConnectionRegistry connections;
    private final DeviceTenantScope tenantScope;
    private final ObjectMapper objectMapper;
    @Value("${sdui.v2.request-timeout-ms:10000}")
    private long timeoutMs;

    public CompletableFuture<ReconcileResult> reconcile(String deviceId) {
        log.info("SD reconcile started: device={}, online={}, connectionGeneration={}", deviceId,
                connections.isOnline(deviceId), connections.currentGeneration(deviceId));
        if (!connections.isOnline(deviceId)) return CompletableFuture.completedFuture(ReconcileResult.failed("offline"));
        long generation = connections.currentGeneration(deviceId);
        return commands.execute(deviceId, V2Names.STORAGE_STATUS_GET, null, V2Names.STORAGE_STATUS_EVENT,
                        null, timeoutMs)
                .thenCompose(status -> {
                    if (!status.completed()) return fail(deviceId, status.error() == null ? "storage_status_incomplete" : status.error());
                    try {
                        StorageStatus storage = parseStorageStatus(status.event());
                        StorageObservation statusObservation = new StorageObservation(storage.state(), storage.supported(),
                                storage.limits(), storage.capacityBytes(), storage.freeBytes(), storage.generation(),
                                storage.pendingTransfer(), storage.pendingTransferKnown(), List.of());
                        tenantScope.runWith(deviceId, () -> resources.recordStorageStatus(deviceId, generation,
                                statusObservation));
                        if (!"ready".equals(storage.state())) {
                            log.warn("SD reconcile stopped: device={}, requestId={}, connectionGeneration={}, stage=storage_state, source=terminal_status_event, state={}, supported={}",
                                    deviceId, status.requestId(), generation, storage.state(), storage.supported());
                            return fail(deviceId, "storage_" + storage.state());
                        }
                        if (!storage.supported()) return fail(deviceId, "storage_unsupported");
                        return scan(deviceId, generation, storage, 0).thenApply(scan -> {
                            if (scan.generationChanged()) {
                                return ReconcileResult.failed("inventory_generation_unstable");
                            }
                            if (!connections.isCurrent(deviceId, generation)) {
                                return ReconcileResult.failed("connection_changed");
                            }
                            StorageObservation observation = new StorageObservation(storage.state(), storage.supported(),
                                    storage.limits(), storage.capacityBytes(), storage.freeBytes(), scan.generation(),
                                    storage.pendingTransfer(), storage.pendingTransferKnown(), scan.items());
                            tenantScope.runWith(deviceId,
                                    () -> resources.publishReconciledStorage(deviceId, generation, observation));
                            DeviceResourcesView view = tenantScope.callWith(deviceId, () -> resources.snapshot(deviceId));
                            log.info("SD reconcile completed: device={}, connectionGeneration={}, inventoryGeneration={}, itemCount={}",
                                    deviceId, generation, scan.generation(), scan.items().size());
                            return new ReconcileResult(true, null, scan.generation(), scan.items().size(), view);
                        }).exceptionallyCompose(error -> fail(deviceId, rootMessage(error)));
                    } catch (RuntimeException e) {
                        log.warn("SD reconcile processing failed: device={}, requestId={}, connectionGeneration={}, stage=storage_status_processing",
                                deviceId, status.requestId(), generation, e);
                        return fail(deviceId, "invalid_storage_status: " + safeMessage(e));
                    }
                }).exceptionallyCompose(error -> fail(deviceId, rootMessage(error)));
    }

    private CompletableFuture<ScanResult> scan(String deviceId, long connectionGeneration,
                                                StorageStatus storage, int retries) {
        return scanPage(deviceId, connectionGeneration, storage, null, 0, new ArrayList<>(), new HashSet<>())
                .thenCompose(result -> {
                    if (!result.generationChanged()) return CompletableFuture.completedFuture(result);
                    if (retries >= MAX_GENERATION_RESCANS) return CompletableFuture.completedFuture(result);
                    return scan(deviceId, connectionGeneration, storage, retries + 1);
                });
    }

    private CompletableFuture<ScanResult> scanPage(String deviceId, long connectionGeneration,
                                                    StorageStatus storage, Long generation, int start,
                                                    List<InventoryItem> collected, HashSet<String> hashes) {
        if (!connections.isCurrent(deviceId, connectionGeneration)) {
            return CompletableFuture.failedFuture(new IllegalStateException("connection_changed"));
        }
        Map<String, Object> body = Map.of("generation", generation == null ? 0L : generation,
                "start", start, "limit", PAGE_SIZE);
        return commands.execute(deviceId, V2Names.RESOURCE_INVENTORY_GET, body,
                        V2Names.RESOURCE_INVENTORY_EVENT, null, timeoutMs)
                .thenCompose(outcome -> {
                    log.info("SD inventory page outcome: device={}, requestId={}, connectionGeneration={}, requestedGeneration={}, start={}, ok={}, error={}, eventReceived={}",
                            deviceId, outcome.requestId(), connectionGeneration, generation, start,
                            outcome.resultOk(), outcome.error(), outcome.event() != null);
                    if (ProtocolErrors.GENERATION_CHANGED.equals(outcome.error())) {
                        return CompletableFuture.completedFuture(new ScanResult(true, generation, List.of()));
                    }
                    if (!outcome.completed()) return CompletableFuture.failedFuture(
                            new IllegalStateException(outcome.error() == null ? "inventory_incomplete" : outcome.error()));
                    try {
                        InventoryPage page = parsePage(outcome.event(), start, generation);
                        if (collected.size() + page.items().size() > Math.min(128, storage.resourceLimit())) {
                            throw new IllegalArgumentException("inventory exceeds advertised resource limit");
                        }
                        for (InventoryItem item : page.items()) {
                            if (!hashes.add(item.sha256())) throw new IllegalArgumentException("duplicate inventory hash");
                            collected.add(item);
                        }
                        if (page.next() == -1) return CompletableFuture.completedFuture(
                                new ScanResult(false, page.generation(), List.copyOf(collected)));
                        if (page.next() <= start || page.next() != start + page.items().size()) {
                            throw new IllegalArgumentException("inventory cursor did not advance by returned item count");
                        }
                        return scanPage(deviceId, connectionGeneration, storage, page.generation(), page.next(),
                                collected, hashes);
                    } catch (RuntimeException e) {
                        return CompletableFuture.failedFuture(e);
                    }
                });
    }

    private CompletableFuture<ReconcileResult> fail(String deviceId, String reason) {
        log.warn("SD reconcile failed: device={}, currentConnectionGeneration={}, reason={}",
                deviceId, connections.currentGeneration(deviceId), reason);
        try {
            tenantScope.runWith(deviceId, () -> resources.markSnapshotInvalid(deviceId, reason));
        } catch (RuntimeException ignored) {
            log.warn("SD reconcile snapshot invalidation failed: device={}, reason={}", deviceId, reason, ignored);
            // Preserve the protocol failure as the visible result when no tenant snapshot exists yet.
        }
        return CompletableFuture.completedFuture(ReconcileResult.failed(reason));
    }

    private StorageStatus parseStorageStatus(JsonNode body) {
        String state = text(body, "state");
        boolean supported = requiredBoolean(body, "supported");
        long capacity = requiredNonnegativeLong(body, "capacity_bytes");
        long free = requiredNonnegativeLong(body, "free_bytes");
        if (free > capacity) throw new IllegalArgumentException("free_bytes exceeds capacity_bytes");
        Long generation = optionalUint32(body.get("generation"));
        if (generation == null) throw new IllegalArgumentException("generation must be uint32");
        int resourceLimit = positiveBoundedInt(body, "resource_limit", 128);
        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("resource_limit", resourceLimit);
        limits.put("max_resource_bytes", positiveBoundedLong(body, "max_resource_bytes", 8L * 1024 * 1024));
        limits.put("max_chunk_bytes", positiveBoundedLong(body, "max_chunk_bytes", 4096));
        limits.put("max_open_files", positiveBoundedLong(body, "max_open_files", 4));
        Map<String, Object> pending = null;
        JsonNode pendingNode = body.get("pending_transfer");
        boolean pendingKnown = pendingNode != null;
        if (pendingNode != null && !pendingNode.isNull()) {
            if (!pendingNode.isObject()) throw new IllegalArgumentException("pending_transfer must be object or null");
            pending = objectMapper.convertValue(pendingNode, Map.class);
        }
        return new StorageStatus(state, supported, capacity, free, generation, resourceLimit, limits, pending, pendingKnown);
    }

    private InventoryPage parsePage(JsonNode body, int expectedStart, Long requestedGeneration) {
        if (requiredNonnegativeLong(body, "start") != expectedStart) throw new IllegalArgumentException("inventory start mismatch");
        long generation = requiredUint32(body, "generation");
        if (requestedGeneration != null && generation != requestedGeneration) {
            throw new IllegalArgumentException("inventory generation changed without generation_changed result");
        }
        long nextValue = requiredLong(body, "next");
        if (nextValue < -1 || nextValue > 128) throw new IllegalArgumentException("invalid inventory next cursor");
        JsonNode itemsNode = body.get("items");
        if (itemsNode == null || !itemsNode.isArray() || itemsNode.size() > PAGE_SIZE) {
            throw new IllegalArgumentException("invalid inventory items page");
        }
        List<InventoryItem> items = new ArrayList<>(itemsNode.size());
        for (JsonNode item : itemsNode) {
            String hash = text(item, "sha256"), type = text(item, "type");
            long size = requiredNonnegativeLong(item, "size");
            items.add(new InventoryItem(hash, type, size));
        }
        return new InventoryPage(generation, (int) nextValue, List.copyOf(items));
    }

    private static boolean requiredBoolean(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || !value.isBoolean()) throw new IllegalArgumentException(field + " must be boolean");
        return value.asBoolean();
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) throw new IllegalArgumentException(field + " must be text");
        return value.asText();
    }

    private static long requiredNonnegativeLong(JsonNode node, String field) {
        long value = requiredLong(node, field);
        if (value < 0) throw new IllegalArgumentException(field + " must be nonnegative");
        return value;
    }

    private static long requiredUint32(JsonNode node, String field) {
        Long value = optionalUint32(node == null ? null : node.get(field));
        if (value == null) throw new IllegalArgumentException(field + " must be uint32");
        return value;
    }

    private static Long optionalUint32(JsonNode value) {
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) return null;
        long number = value.longValue();
        return number >= 0 && number <= 0xffff_ffffL ? number : null;
    }

    private static long requiredLong(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) {
            throw new IllegalArgumentException(field + " must be an integer");
        }
        return value.longValue();
    }

    private static int positiveBoundedInt(JsonNode node, String field, int max) {
        long value = requiredNonnegativeLong(node, field);
        if (value < 1 || value > max) throw new IllegalArgumentException(field + " out of range");
        return (int) value;
    }

    private static long positiveBoundedLong(JsonNode node, String field, long max) {
        long value = requiredNonnegativeLong(node, field);
        if (value < 1 || value > max) throw new IllegalArgumentException(field + " out of range");
        return value;
    }

    private static String rootMessage(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null) {
            if (persistenceFailure(cause)) return safeMessage(cause);
            cause = cause.getCause();
        }
        return safeMessage(cause);
    }

    private static String safeMessage(Throwable error) {
        if (error instanceof org.springframework.dao.OptimisticLockingFailureException
                || error instanceof jakarta.persistence.OptimisticLockException) return "storage_snapshot_conflict";
        if (persistenceFailure(error)) return "storage_snapshot_update_failed";
        String message = error.getMessage();
        return message == null || message.isBlank() ? "reconcile_failed"
                : message.substring(0, Math.min(message.length(), 180));
    }

    private static boolean persistenceFailure(Throwable error) {
        return error instanceof org.springframework.dao.DataAccessException
                || error instanceof jakarta.persistence.PersistenceException || error instanceof java.sql.SQLException;
    }

    private record StorageStatus(String state, boolean supported, long capacityBytes, long freeBytes,
                                 Long generation, int resourceLimit, Map<String, Object> limits,
                                 Map<String, Object> pendingTransfer, boolean pendingTransferKnown) {}
    private record InventoryPage(long generation, int next, List<InventoryItem> items) {}
    private record ScanResult(boolean generationChanged, long generation, List<InventoryItem> items) {}
    public record ReconcileResult(boolean complete, String reason, Long generation, int resourceCount,
                                  DeviceResourcesView snapshot) {
        private static ReconcileResult failed(String reason) {
            return new ReconcileResult(false, reason, null, 0, null);
        }
    }
}
