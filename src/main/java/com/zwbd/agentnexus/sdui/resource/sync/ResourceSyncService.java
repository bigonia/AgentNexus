package com.zwbd.agentnexus.sdui.resource.sync;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService;
import com.zwbd.agentnexus.sdui.resource.device.DeviceResourceService;
import com.zwbd.agentnexus.sdui.resource.device.DeviceResourceService.DeviceResourcesView;
import com.zwbd.agentnexus.sdui.resource.device.DeviceResourceService.SyncTarget;
import com.zwbd.agentnexus.sdui.resource.sync.ResourceSyncJobService.JobView;
import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;
import com.zwbd.agentnexus.sdui.v2.protocol.SdResourceBlockCodec;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.session.DeviceRuntimeReadyEvent;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService.Outcome;
import com.zwbd.agentnexus.sdui.v2.resource.SdCommandService;
import com.zwbd.agentnexus.sdui.v2.resource.SdEventAwaiter;
import com.zwbd.agentnexus.sdui.v2.resource.SdInventoryReconciler;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.IOException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Durable, one-device-at-a-time SDR1 transfer orchestration. */
@Slf4j
@Service
@RequiredArgsConstructor
public class ResourceSyncService {
    private static final int MAX_BLOCK_RETRIES = 5;
    private static final int MAX_COMMIT_RETRIES = 3;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String PLATFORM_BOOT_ID = java.util.UUID.randomUUID().toString();
    private final DeviceResourceService deviceResources;
    private final com.zwbd.agentnexus.sdui.resource.device.SdOperationQueue sdQueue;
    private final Map<String, CompletableFuture<Void>> sdCompletions = new ConcurrentHashMap<>();
    private final Set<String> scheduledJobs = ConcurrentHashMap.newKeySet();
    private final ResourceCatalogService catalog;
    private final ResourceSyncJobService jobs;
    private final SdCommandService commands;
    private final PlatformRequestService requests;
    private final SdInventoryReconciler reconciler;
    private final DeviceConnectionRegistry connections;
    private final DeviceTenantScope tenantScope;
    private final ResourceSyncProperties syncProperties;
    private final V2ProtocolProperties protocolProperties;
    private final CapabilityRegistryV2 capabilities;
    private final Set<String> activeDevices = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService retries = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "sdui-resource-sync-retries");
        thread.setDaemon(true);
        return thread;
    });

    @Transactional
    public JobView ensurePresent(String deviceId, String resourceId) {
        deviceResources.assertOwnedDevice(deviceId);
        SyncTarget target = tenantCall(deviceId, () -> deviceResources.syncTarget(deviceId, resourceId))
                .orElseThrow(() -> new IllegalArgumentException("resource not found"));
        if (!connections.isOnline(deviceId)) throw new IllegalStateException("device is offline");
        if (!supportsImport(capabilities.schemaFor(deviceId).orElse(null))) {
            throw new IllegalStateException("terminal schema does not support SD resource import");
        }
        JobView job = tenantCall(deviceId, () -> jobs.ensureTransfer(deviceId, resourceId, target.sha256(), target.type(),
                target.size()));
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                schedule(job.jobId(), deviceId, 0);
            }
        });
        return job;
    }

    public java.util.Optional<JobView> findJob(String deviceId, String jobId) {
        deviceResources.assertOwnedDevice(deviceId);
        return tenantCall(deviceId, () -> {
            deviceResources.assertOwnedDevice(deviceId);
            return jobs.find(jobId).filter(job -> deviceId.equals(job.deviceId()));
        });
    }

    public java.util.List<JobView> listJobs(String deviceId) {
        deviceResources.assertOwnedDevice(deviceId);
        return tenantCall(deviceId, () -> {
            deviceResources.assertOwnedDevice(deviceId);
            return jobs.listForDevice(deviceId);
        });
    }

    public void deleteJob(String deviceId, String jobId) {
        deviceResources.assertOwnedDevice(deviceId);
        tenantScope.runWith(deviceId, () -> jobs.deleteTerminalTransfer(deviceId, jobId));
    }

    public JobView retry(String deviceId, String jobId) {
        deviceResources.assertOwnedDevice(deviceId);
        JobView job = tenantCall(deviceId, () -> jobs.find(jobId)
                .filter(found -> deviceId.equals(found.deviceId())).map(found -> {
                    deviceResources.assertOwnedDevice(deviceId);
                    return found;
                }).orElse(null));
        if (job == null || !"transfer".equals(job.kind())) throw new IllegalArgumentException("job not found");
        JobView retried = tenantCall(deviceId, () -> jobs.retryFailed(jobId)
                .orElseThrow(() -> new IllegalStateException("job is not retryable")));
        schedule(retried.jobId(), deviceId, 0);
        return retried;
    }

    public JobView cancel(String deviceId, String jobId) {
        deviceResources.assertOwnedDevice(deviceId);
        JobView job = tenantCall(deviceId, () -> jobs.find(jobId)
                .filter(found -> deviceId.equals(found.deviceId())).map(found -> {
                    deviceResources.assertOwnedDevice(deviceId);
                    return found;
                }).orElse(null));
        if (job == null || !"transfer".equals(job.kind())) throw new IllegalArgumentException("job not found");
        JobView requested = tenantCall(deviceId, () -> jobs.requestCancellation(jobId,
                connections.currentGeneration(deviceId), syncProperties.getLeaseMs())
                .orElseThrow(() -> new IllegalStateException("job is already terminal")));
        schedule(jobId, deviceId, 0);
        return requested;
    }

    @EventListener
    public void onRuntimeReady(DeviceRuntimeReadyEvent event) {
        recoverDueForDevice(event.deviceId());
        retries.schedule(() -> recoverDueForDevice(event.deviceId()), syncProperties.getLeaseMs(), TimeUnit.MILLISECONDS);
    }

    private void recoverDueForDevice(String deviceId) {
        try {
            List<JobView> pending = tenantCall(deviceId, () -> {
                jobs.recoverExpiredLeases(deviceId);
                return jobs.dueJobs(LocalDateTime.now(), 100);
            });
            pending.stream().filter(job -> deviceId.equals(job.deviceId()) && "transfer".equals(job.kind()))
                    .forEach(job -> schedule(job.jobId(), deviceId, 0));
        } catch (RuntimeException e) {
            log.warn("设备资源恢复扫描失败: device={}, error={}", deviceId, e.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "${sdui.resources.job-poll-ms:1000}")
    public void scheduleDueImports() {
        for (String deviceId : connections.onlineDeviceIds()) {
            try {
                List<JobView> due = tenantCall(deviceId, () -> {
                    jobs.recoverExpiredLeases(deviceId);
                    return jobs.dueJobs(LocalDateTime.now(), 32);
                });
                due.stream().filter(job -> deviceId.equals(job.deviceId()) && "transfer".equals(job.kind()))
                        .forEach(job -> schedule(job.jobId(), deviceId, 0));
            } catch (RuntimeException error) {
                log.debug("SD resource import scan skipped: device={}, reason={}", deviceId, error.getMessage());
            }
        }
    }

    private void schedule(String jobId, String deviceId, long delayMs) {
        if (delayMs > 0) {
            retries.schedule(() -> schedule(jobId, deviceId, 0), delayMs, TimeUnit.MILLISECONDS);
            return;
        }
        JobView queued;
        try {
            queued = tenantCall(deviceId, () -> jobs.find(jobId).filter(job -> deviceId.equals(job.deviceId())).orElse(null));
        } catch (RuntimeException e) {
            log.warn("资源任务无法装载: job={}, error={}", jobId, e.getMessage());
            return;
        }
        if (queued == null || !scheduledJobs.add(jobId)) return;
        sdQueue.submit(deviceId, () -> {
            activeDevices.add(deviceId);
            var completion = new CompletableFuture<Void>();
            sdCompletions.put(deviceId, completion);
            try { tenantScope.runWith(deviceId, () -> start(deviceId, jobId)); }
            catch (RuntimeException error) {
                log.error("资源任务启动失败: device={}, job={}", deviceId, jobId, error);
                finishSd(deviceId);
            }
            return completion;
        }).whenComplete((ignored, error) -> scheduledJobs.remove(jobId));
    }

    private void finishSd(String deviceId) {
        activeDevices.remove(deviceId);
        var completion = sdCompletions.remove(deviceId);
        if (completion != null) completion.complete(null);
    }

    private void start(String deviceId, String jobId) {
        deviceResources.assertOwnedDevice(deviceId);
        JobView prior = jobs.find(jobId).orElse(null);
        if (prior == null) { finishSd(deviceId); return; }
        long generation = connections.currentGeneration(deviceId);
        String previousTransferId = PLATFORM_BOOT_ID.equals(prior.params().get("platformBootId"))
                && prior.connectionGeneration() != null
                && prior.connectionGeneration() == generation ? prior.transferId() : null;
        int repairCount = (int) number(prior.params().get("commitRepairCount"), 0);
        if (!connections.isOnline(deviceId)) {
            jobs.claim(jobId, generation, syncProperties.getLeaseMs());
            deferOffline(deviceId, jobId, "preparing", ProtocolErrors.NOT_CONNECTED, 2_000);
            return;
        }
        JobView job = jobs.claim(jobId, generation, syncProperties.getLeaseMs()).orElse(null);
        if (job == null) { finishSd(deviceId); return; }
        jobs.param(jobId, "platformBootId", PLATFORM_BOOT_ID);
        String resourceId = job.resourceId();
        SyncTarget target = deviceResources.syncTarget(deviceId, resourceId).orElse(null);
        if (job.cancelRequested()) {
            cancelTransfer(deviceId, jobId, target, generation);
            return;
        }
        if (target == null || !target.sha256().equals(job.sha256()) || target.size() != job.size()) {
            failAndClean(deviceId, jobId, "resource_missing_or_changed");
            return;
        }
        reconciler.reconcile(deviceId).whenComplete((reconciled, error) -> withTenant(deviceId, () -> {
            if (error != null || reconciled == null || !reconciled.complete()) {
                handleError(deviceId, jobId, "reconcile", error == null
                        ? reconciled == null ? "reconcile_failed" : reconciled.reason() : rootMessage(error));
                return;
            }
            if (!reconciled.snapshot().pendingTransferKnown()) {
                handleError(deviceId, jobId, "preparing", "pending_transfer_state_unsupported");
                return;
            }
            var observed = findObserved(reconciled.snapshot(), target.sha256());
            if (observed != null) {
                if (matchesTarget(observed, target)) finishCompleted(deviceId, jobId);
                else finish(deviceId, jobId, false, "terminal_resource_metadata_mismatch");
                return;
            }
            Map<String, Object> pending = reconciled.snapshot().pendingTransfer();
            String pendingHash = pending == null ? null : string(pending.get("sha256"));
            if (pendingHash != null && !pendingHash.equals(target.sha256())) {
                JobView pendingOwner = jobs.activeTransfer(deviceId, pendingHash)
                        .filter(active -> !active.jobId().equals(jobId)).orElse(null);
                if (pendingOwner != null) {
                    defer(deviceId, jobId, "preparing", "pending_transfer_owned_by_active_import", 2_000);
                    schedule(pendingOwner.jobId(), deviceId, 0);
                } else abortUnexpectedTransfer(deviceId, jobId, target, generation, pendingHash);
            } else {
                begin(deviceId, jobId, target, generation,
                        pendingHash == null ? null : previousTransferId, repairCount);
            }
        }));
    }

    private void abortUnexpectedTransfer(String deviceId, String jobId, SyncTarget target,
                                         long generation, String pendingHash) {
        requests.send(deviceId, V2Names.RESOURCE_TRANSFER_ABORT, Map.of("sha256", pendingHash),
                        syncProperties.getStateTimeoutMs())
                .whenComplete((result, error) -> withTenant(deviceId, () -> {
                    if (error != null || result == null || !result.ok()) {
                        handleError(deviceId, jobId, "abort", error == null ? result == null ? "abort_unknown"
                                : result.error() : rootMessage(error));
                        return;
                    }
                    commands.execute(deviceId, V2Names.STORAGE_STATUS_GET, null,
                                    V2Names.STORAGE_STATUS_EVENT, null, syncProperties.getStateTimeoutMs())
                            .whenComplete((status, statusError) -> withTenant(deviceId, () -> {
                                if (statusError != null || status == null || !status.completed()) {
                                    handleError(deviceId, jobId, "abort", statusError == null
                                            ? status == null ? "storage_status_unknown" : status.error()
                                            : rootMessage(statusError));
                                    return;
                                }
                                JsonNode pending = status.event().get("pending_transfer");
                                if (!"ready".equals(string(status.event().get("state")))
                                        || !status.event().path("supported").asBoolean(false)
                                        || pending == null || !pending.isNull()) {
                                    handleError(deviceId, jobId, "abort", "pending_transfer_not_released");
                                    return;
                                }
                                begin(deviceId, jobId, target, generation, null, 0);
                            }));
                }));
    }

    private void begin(String deviceId, String jobId, SyncTarget target, long generation,
                       String reuseTransferId, int restartCount) {
        String transferId = reuseTransferId == null ? newTransferId() : reuseTransferId;
        phase(deviceId, jobId, "preparing", null, transferId);
        Map<String, Object> body = Map.of("sha256", target.sha256(), "type", target.type(),
                "size", target.size(), "transfer_id", transferId);
        commands.execute(deviceId, V2Names.RESOURCE_TRANSFER_BEGIN, body,
                        V2Names.RESOURCE_TRANSFER_STATE_EVENT, target.sha256(), syncProperties.getStateTimeoutMs())
                .whenComplete((outcome, error) -> withTenant(deviceId, () -> {
                    if (!sameGeneration(deviceId, generation)) { handleError(deviceId, jobId, "begin", ProtocolErrors.NOT_CONNECTED); return; }
                    if (error != null || outcome == null || !outcome.completed()) {
                        String beginError = error == null ? outcome == null ? "begin_unknown" : outcome.error() : rootMessage(error);
                        if (isResourceCorruption(beginError)) {
                            repairExistingContent(deviceId, jobId, target, generation, transferId, beginError);
                        } else handleError(deviceId, jobId, "begin", beginError);
                        return;
                    }
                    JsonNode event = outcome.event();
                    String state = string(event.get("state"));
                    if ("error".equals(state) && isResourceCorruption(string(event.get("error")))) {
                        repairExistingContent(deviceId, jobId, target, generation, transferId, string(event.get("error")));
                        return;
                    }
                    if (!transferId.equals(string(event.get("transfer_id")))) {
                        handleError(deviceId, jobId, "begin", "begin_transfer_id_mismatch");
                        return;
                    }
                    if ("complete".equals(state)) { verifyComplete(deviceId, jobId, target); return; }
                    if (!"receiving".equals(state)) {
                        handleError(deviceId, jobId, "begin", string(event.get("error")) == null
                                ? "invalid_begin_state" : string(event.get("error")));
                        return;
                    }
                    Long offset = uint32(event.get("safe_offset"));
                    if (offset == null || offset > target.size()) { handleError(deviceId, jobId, "begin", "invalid_safe_offset"); return; }
                    phase(deviceId, jobId, "block", offset, transferId);
                    transferNext(deviceId, jobId, target, generation, transferId, offset, 0, restartCount);
                }));
    }

    private void repairExistingContent(String deviceId, String jobId, SyncTarget target, long generation,
                                       String transferId, String reason) {
        final String[] repairReason = {reason};
        JobView job = jobs.find(jobId).orElse(null);
        if (job == null || number(job.params().get("completedRepairCount"), 0) >= 1) {
            finish(deviceId, jobId, false, reason == null ? "completed_resource_corrupt" : reason);
            return;
        }
        jobs.param(jobId, "completedRepairCount", 1);
        commands.execute(deviceId, V2Names.RESOURCE_TRANSFER_PROGRESS, Map.of("sha256", target.sha256()),
                        V2Names.RESOURCE_TRANSFER_STATE_EVENT, target.sha256(), syncProperties.getStateTimeoutMs())
                .whenComplete((progress, error) -> withTenant(deviceId, () -> {
                    if (error == null && progress != null && progress.completed()) {
                        JsonNode event = progress.event();
                        String state = string(event.get("state"));
                        if ("complete".equals(state)) { verifyComplete(deviceId, jobId, target); return; }
                        if ("receiving".equals(state)) {
                            abortForRestart(deviceId, jobId, target, generation,
                                    string(event.get("transfer_id")) == null ? transferId : string(event.get("transfer_id")), 1);
                            return;
                        }
                        repairReason[0] = string(event.get("error")) == null ? repairReason[0] : string(event.get("error"));
                    } else if (error == null && progress != null && progress.error() != null) {
                        repairReason[0] = progress.error();
                    }
                    if (!isResourceCorruption(repairReason[0])) { handleError(deviceId, jobId, "progress", repairReason[0]); return; }
                    requests.send(deviceId, V2Names.RESOURCE_REMOVE, Map.of("sha256", target.sha256()),
                                    syncProperties.getStateTimeoutMs())
                            .whenComplete((removed, removeError) -> withTenant(deviceId, () -> {
                                if (removeError != null || removed == null || !removed.ok()) {
                                    handleError(deviceId, jobId, "remove_corrupt", removeError == null
                                            ? removed == null ? "remove_unknown" : removed.error() : rootMessage(removeError));
                                    return;
                                }
                                reconciler.reconcile(deviceId).whenComplete((snapshot, reconcileError) -> withTenant(deviceId, () -> {
                                    if (reconcileError != null || snapshot == null || !snapshot.complete()) {
                                        handleError(deviceId, jobId, "reconcile", reconcileError == null
                                                ? snapshot == null ? "reconcile_failed" : snapshot.reason()
                                                : rootMessage(reconcileError));
                                        return;
                                    }
                                    if (snapshot.snapshot().items().stream().anyMatch(item -> target.sha256().equals(item.sha256()))) {
                                        jobs.failAfterCleanup(jobId, "corrupt_resource_still_present");
                                        finishSd(deviceId);
                                        return;
                                    }
                                    begin(deviceId, jobId, target, generation, null, 0);
                                }));
                            }));
                }));
    }

    private static boolean isResourceCorruption(String error) {
        return ProtocolErrors.HASH_MISMATCH.equals(error) || ProtocolErrors.INVALID_RESOURCE.equals(error)
                || ProtocolErrors.NOT_FOUND.equals(error);
    }

    private void transferNext(String deviceId, String jobId, SyncTarget target, long generation,
                              String transferId, long offset, int retryAtOffset, int commitRetries) {
        if (cancellationRequested(jobId)) { cancelTransfer(deviceId, jobId, target, generation); return; }
        if (!sameGeneration(deviceId, generation)) { handleError(deviceId, jobId, "block", ProtocolErrors.NOT_CONNECTED); return; }
        if (offset >= target.size()) { commit(deviceId, jobId, target, generation, transferId, commitRetries); return; }
        DeviceResourcesView view = tenantCall(deviceId, () -> deviceResources.snapshot(deviceId));
        long advertisedChunk = number(view.limits().get("max_chunk_bytes"), 4096);
        long platformLimit = (long) protocolProperties.maxBinaryPayloadBytes() - SdResourceBlockCodec.METADATA_BYTES;
        long effectiveChunk = Math.min(Math.min(4096, advertisedChunk), platformLimit);
        if (effectiveChunk < 1) { handleError(deviceId, jobId, "block", "binary_payload_limit_too_small"); return; }
        int chunkSize = (int) effectiveChunk;
        int length = (int) Math.min(chunkSize, target.size() - offset);
        CompletableFuture.supplyAsync(() -> {
            return tenantCall(deviceId, () -> {
                try { return catalog.readResourceChunk(target.resourceId(), offset, length); }
                catch (IOException e) { throw new CompletionException(e); }
            });
        }).thenCompose(data -> {
            if (data.length != length) return CompletableFuture.failedFuture(new IllegalStateException("resource_file_truncated"));
            phase(deviceId, jobId, "block", offset, transferId);
            java.util.Optional<CompletableFuture<SdEventAwaiter.BlockAcknowledgement>> dispatched = tenantCall(deviceId,
                    () -> jobs.dispatchIfNotCancelled(jobId, () -> commands.sendBlock(deviceId, generation,
                            transferId, target.sha256(), offset, data, syncProperties.getBlockAckTimeoutMs())));
            if (dispatched.isEmpty()) {
                return CompletableFuture.failedFuture(new IllegalStateException("cancellation_requested"));
            }
            return dispatched.get().handle((ack, error) -> new AckResult(ack, error, length));
        }).whenComplete((ackResult, error) -> withTenant(deviceId, () -> {
            if (error != null) { handleError(deviceId, jobId, "block", rootMessage(error)); return; }
            if (ackResult.error() == null && ackResult.ack() != null) {
                JsonNode body = ackResult.ack().body();
                if ("complete".equals(string(body.get("state")))) { verifyComplete(deviceId, jobId, target); return; }
                if ("receiving".equals(string(body.get("state"))) && ackResult.ack().confirmsExpectedOffset()) {
                    long nextOffset = ackResult.ack().expectedOffset();
                    phase(deviceId, jobId, "block", nextOffset, transferId);
                    transferNext(deviceId, jobId, target, generation, transferId, nextOffset, 0, 0);
                    return;
                }
            }
            queryProgress(deviceId, jobId, target, generation, transferId, offset,
                    retryAtOffset + 1, commitRetries);
        }));
    }

    private void queryProgress(String deviceId, String jobId, SyncTarget target, long generation,
                               String transferId, long previousOffset, int retryAtOffset, int commitRetries) {
        commands.execute(deviceId, V2Names.RESOURCE_TRANSFER_PROGRESS, Map.of("sha256", target.sha256()),
                        V2Names.RESOURCE_TRANSFER_STATE_EVENT, target.sha256(), syncProperties.getStateTimeoutMs())
                .whenComplete((progress, error) -> withTenant(deviceId, () -> {
                    if (error != null || progress == null || !progress.completed()) {
                        handleError(deviceId, jobId, "progress", error == null
                                ? progress == null ? "progress_unknown" : progress.error() : rootMessage(error));
                        return;
                    }
                    JsonNode event = progress.event();
                    String state = string(event.get("state"));
                    if ("complete".equals(state)) { verifyComplete(deviceId, jobId, target); return; }
                    if (!"receiving".equals(state)) {
                        handleError(deviceId, jobId, "progress", string(event.get("error")) == null
                                ? "invalid_progress_state" : string(event.get("error")));
                        return;
                    }
                    Long offset = uint32(event.get("safe_offset"));
                    if (offset == null || offset > target.size()) { handleError(deviceId, jobId, "progress", "invalid_progress_offset"); return; }
                    if (offset == previousOffset && retryAtOffset >= MAX_BLOCK_RETRIES) {
                        defer(deviceId, jobId, "block", "block_not_persisted", backoff(retryAtOffset));
                        return;
                    }
                    phase(deviceId, jobId, "block", offset, transferId);
                    transferNext(deviceId, jobId, target, generation, transferId, offset,
                            offset == previousOffset ? retryAtOffset : 0, commitRetries);
                }));
    }

    private void commit(String deviceId, String jobId, SyncTarget target, long generation,
                        String transferId, int commitRetries) {
        phase(deviceId, jobId, "commit", target.size(), transferId);
        commands.execute(deviceId, V2Names.RESOURCE_TRANSFER_COMMIT,
                        Map.of("sha256", target.sha256()), V2Names.RESOURCE_TRANSFER_STATE_EVENT,
                        target.sha256(), syncProperties.getStateTimeoutMs())
                .whenComplete((outcome, error) -> withTenant(deviceId, () -> {
                    if (error == null && outcome != null && outcome.completed()
                            && "complete".equals(string(outcome.event().get("state")))) {
                        verifyComplete(deviceId, jobId, target);
                        return;
                    }
                    String errorCode = error == null ? outcome == null ? "commit_unknown" : outcome.error()
                            : rootMessage(error);
                    if (ProtocolErrors.HASH_MISMATCH.equals(errorCode) || ProtocolErrors.INVALID_RESOURCE.equals(errorCode)) {
                        if (commitRetries >= 1) { failAndClean(deviceId, jobId, errorCode); return; }
                        abortForRestart(deviceId, jobId, target, generation, transferId, commitRetries + 1);
                        return;
                    }
                    queryProgress(deviceId, jobId, target, generation, transferId, target.size(),
                            0, commitRetries + 1);
                }));
    }

    private void abortForRestart(String deviceId, String jobId, SyncTarget target, long generation,
                                 String transferId, int restartCount) {
        requests.send(deviceId, V2Names.RESOURCE_TRANSFER_ABORT, Map.of("sha256", target.sha256()),
                        syncProperties.getStateTimeoutMs())
                .whenComplete((abort, error) -> withTenant(deviceId, () -> {
                    if (error != null || abort == null || !abort.ok()) {
                        handleError(deviceId, jobId, "abort", error == null ? abort == null ? "abort_unknown"
                                : abort.error() : rootMessage(error));
                        return;
                    }
                    commands.execute(deviceId, V2Names.STORAGE_STATUS_GET, null,
                                    V2Names.STORAGE_STATUS_EVENT, null, syncProperties.getStateTimeoutMs())
                            .whenComplete((status, statusError) -> withTenant(deviceId, () -> {
                                if (statusError != null || status == null || !status.completed()) {
                                    handleError(deviceId, jobId, "abort", statusError == null
                                            ? status == null ? "storage_status_unknown" : status.error()
                                            : rootMessage(statusError));
                                    return;
                                }
                                JsonNode pending = status.event().get("pending_transfer");
                                if (!"ready".equals(string(status.event().get("state")))
                                        || !status.event().path("supported").asBoolean(false)
                                        || pending == null || !pending.isNull()) {
                                    handleError(deviceId, jobId, "abort", "abort_not_confirmed"); return;
                                }
                                jobs.param(jobId, "commitRepairCount", restartCount);
                                begin(deviceId, jobId, target, generation, null, restartCount);
                            }));
                }));
    }

    private void verifyComplete(String deviceId, String jobId, SyncTarget target) {
        // A correlated terminal complete event is the transfer's completion evidence. Persist it
        // before refreshing the inventory so a read failure can never trigger another upload.
        JobView completed = tenantCall(deviceId, () -> jobs.completeImport(jobId).orElse(null));
        if (completed == null) { finishSd(deviceId); return; }
        finishSd(deviceId);
        reconciler.reconcile(deviceId).whenComplete((result, error) -> withTenant(deviceId, () -> {
            if (error != null || result == null || !result.complete()) {
                String reason = error == null ? result == null ? "reconcile_failed" : result.reason() : rootMessage(error);
                jobs.completionRefreshWarning(jobId, "import_complete_inventory_refresh_failed: " + reason);
                return;
            }
            if (!matchesTarget(findObserved(result.snapshot(), target.sha256()), target)) {
                jobs.completionRefreshWarning(jobId, "import_complete_inventory_did_not_confirm_resource");
            }
        }));
    }

    private void handleError(String deviceId, String jobId, String phase, String error) {
        if (cancellationRequested(jobId)) {
            String resourceId = tenantCall(deviceId, () -> jobs.find(jobId).map(JobView::resourceId).orElse(null));
            cancelTransfer(deviceId, jobId, resourceId == null ? null
                            : tenantCall(deviceId, () -> deviceResources.syncTarget(deviceId, resourceId).orElse(null)),
                    connections.currentGeneration(deviceId));
            return;
        }
        if (error == null) error = "unknown_error";
        if (ProtocolErrors.NOT_CONNECTED.equals(error)) {
            deferOffline(deviceId, jobId, phase, error, 2_000);
            return;
        }
        if (List.of(ProtocolErrors.BUSY, ProtocolErrors.QUEUE_FULL, ProtocolErrors.TIMEOUT,
                ProtocolErrors.NOT_CONNECTED, ProtocolErrors.STORAGE_UNAVAILABLE,
                ProtocolErrors.GENERATION_CHANGED,
                "pending_transfer_owned_by_active_import",
                "event_timeout", "inventory_generation_unstable", "storage_starting", "storage_recovering")
                .contains(error)) {
            JobView job = tenantCall(deviceId, () -> jobs.find(jobId).orElse(null));
            if (job != null && job.attempt() >= syncProperties.getMaxRecoveryAttempts()) {
                pauseForUser(deviceId, jobId, phase, error);
            } else {
                defer(deviceId, jobId, phase, error, backoff(job == null ? 0 : job.attempt()));
            }
        } else failAndClean(deviceId, jobId, error);
    }

    private boolean cancellationRequested(String jobId) {
        JobView job = jobs.find(jobId).orElse(null);
        return job != null && job.cancelRequested();
    }

    private void failAndClean(String deviceId, String jobId, String error) {
        JobView job = tenantCall(deviceId, () -> jobs.find(jobId).orElse(null));
        if (job == null) { finishSd(deviceId); return; }
        if (!job.cleanupPending()) {
            finish(deviceId, jobId, false, error);
            return;
        }
        tenantCall(deviceId, () -> jobs.requestFailureCleanup(jobId, error).orElse(null));
        cancelTransfer(deviceId, jobId, tenantCall(deviceId,
                () -> job.resourceId() == null ? Optional.<SyncTarget>empty()
                        : deviceResources.syncTarget(deviceId, job.resourceId())).orElse(null),
                connections.currentGeneration(deviceId));
    }

    private void cancelTransfer(String deviceId, String jobId, SyncTarget target, long generation) {
        JobView active = jobs.find(jobId).orElse(null);
        if (active != null && !"running".equals(active.state())) {
            jobs.claim(jobId, generation, syncProperties.getLeaseMs());
        }
        if (!sameGeneration(deviceId, generation) || !connections.isOnline(deviceId)) {
            deferOffline(deviceId, jobId, "cleaning", ProtocolErrors.NOT_CONNECTED, 2_000);
            return;
        }
        commands.execute(deviceId, V2Names.STORAGE_STATUS_GET, null, V2Names.STORAGE_STATUS_EVENT, null,
                        syncProperties.getStateTimeoutMs())
                .whenComplete((status, error) -> withTenant(deviceId, () -> {
                    if (error != null || status == null || !status.completed()) {
                        defer(deviceId, jobId, "cleaning", error == null
                                ? status == null ? "storage_status_unknown" : status.error() : rootMessage(error), 2_000);
                        return;
                    }
                    JsonNode event = status.event();
                    JsonNode pending = event.get("pending_transfer");
                    if (!"ready".equals(string(event.get("state"))) || !event.path("supported").asBoolean(false)
                            || pending == null) {
                        defer(deviceId, jobId, "cleaning", "pending_transfer_state_unsupported", 2_000);
                        return;
                    }
                    String pendingHash = string(pending.get("sha256"));
                    JobView cancelling = jobs.find(jobId).orElse(null);
                    if (cancelling == null) { finishSd(deviceId); return; }
                    if (pending.isNull()) {
                        settleWithoutPending(deviceId, jobId, target);
                        return;
                    }
                    if (!pending.isObject() || pendingHash == null) {
                        defer(deviceId, jobId, "cleaning", "pending_transfer_unreadable", 2_000);
                        return;
                    }
                    if (!pendingHash.equals(cancelling.sha256())) {
                        settleWithoutPending(deviceId, jobId, target);
                        return;
                    }
                    requests.send(deviceId, V2Names.RESOURCE_TRANSFER_ABORT, Map.of("sha256", pendingHash),
                                    syncProperties.getStateTimeoutMs())
                            .whenComplete((abort, abortError) -> withTenant(deviceId, () -> {
                                if (abortError != null || abort == null || !abort.ok()) {
                                    defer(deviceId, jobId, "cleaning", abortError == null
                                            ? abort == null ? "abort_unknown" : abort.error() : rootMessage(abortError), 2_000);
                                    return;
                                }
                                commands.execute(deviceId, V2Names.STORAGE_STATUS_GET, null,
                                                V2Names.STORAGE_STATUS_EVENT, null, syncProperties.getStateTimeoutMs())
                                        .whenComplete((proof, proofError) -> withTenant(deviceId, () -> {
                                            JsonNode proofPending = proof == null || !proof.completed() ? null
                                                    : proof.event().get("pending_transfer");
                                            if (proofError != null || proof == null || !proof.completed()
                                                    || !"ready".equals(string(proof.event().get("state")))
                                                    || !proof.event().path("supported").asBoolean(false)
                                                    || proofPending == null || !proofPending.isNull()) {
                                                defer(deviceId, jobId, "cleaning", "abort_not_confirmed", 2_000);
                                                return;
                                            }
                                            settleWithoutPending(deviceId, jobId, target);
                                        }));
                            }));
                }));
    }

    private void settleWithoutPending(String deviceId, String jobId, SyncTarget target) {
        reconciler.reconcile(deviceId).whenComplete((scan, error) -> withTenant(deviceId, () -> {
            if (error != null || scan == null || !scan.complete()) {
                defer(deviceId, jobId, "cleaning", error == null
                        ? scan == null ? "reconcile_failed" : scan.reason() : rootMessage(error), 2_000);
                return;
            }
            JobView job = jobs.find(jobId).orElse(null);
            if (job == null) { finishSd(deviceId); return; }
            boolean complete = scan.snapshot().items().stream().anyMatch(item -> job.sha256().equals(item.sha256())
                    && job.type().equals(item.type()) && job.size() != null && job.size() == item.size());
            if (complete) jobs.completedBeforeCancellation(jobId);
            else if (job.params().get("cleanupForError") instanceof String failure) jobs.failAfterCleanup(jobId, failure);
            else jobs.cancel(jobId);
            finishSd(deviceId);
        }));
    }

    private void defer(String deviceId, String jobId, String phase, String error, long delayMs) {
        JobView job = tenantCall(deviceId, () -> jobs.waiting(jobId, phase, error, delayMs).orElse(null));
        if (job != null && job.attempt() <= syncProperties.getMaxRecoveryAttempts()) {
            finishSd(deviceId);
            schedule(jobId, deviceId, delayMs);
        } else if (job != null) {
            pauseForUser(deviceId, jobId, phase, error);
        } else finishSd(deviceId);
    }

    private void pauseForUser(String deviceId, String jobId, String phase, String error) {
        JobView paused = tenantCall(deviceId, () -> jobs.pauseForUser(jobId, phase, error).orElse(null));
        finishSd(deviceId);
        if (paused == null) {
            JobView current = tenantCall(deviceId, () -> jobs.find(jobId).orElse(null));
            if (current != null && (current.cancelRequested() || "cancelling".equals(current.state()))) {
                schedule(jobId, deviceId, 0);
            }
        }
    }

    private void deferOffline(String deviceId, String jobId, String phase, String error, long delayMs) {
        tenantCall(deviceId, () -> jobs.pausedOffline(jobId, phase, error, delayMs).orElse(null));
        finishSd(deviceId);
    }

    private void finish(String deviceId, String jobId, boolean success, String error) {
        tenantRun(deviceId, () -> jobs.finish(jobId, success, error));
        finishSd(deviceId);
        if (success) log.info("SD resource transfer complete: device={}, job={}", deviceId, jobId);
        else log.warn("SD resource transfer failed: device={}, job={}, error={}", deviceId, jobId, error);
    }

    private void finishCompleted(String deviceId, String jobId) {
        tenantRun(deviceId, () -> jobs.completeImport(jobId));
        finishSd(deviceId);
        log.info("SD resource import complete: device={}, job={}", deviceId, jobId);
    }

    private void phase(String deviceId, String jobId, String phase, Long offset, String transferId) {
        tenantRun(deviceId, () -> jobs.phase(jobId, phase, offset, transferId, syncProperties.getLeaseMs()));
    }

    private boolean sameGeneration(String deviceId, long generation) {
        return connections.isCurrent(deviceId, generation);
    }

    private <T> T tenantCall(String deviceId, Supplier<T> call) {
        return tenantScope.callWith(deviceId, call);
    }

    private void tenantRun(String deviceId, Runnable action) {
        tenantScope.runWith(deviceId, action);
    }

    private void withTenant(String deviceId, Runnable action) {
        try { tenantRun(deviceId, action); }
        catch (RuntimeException e) {
            log.error("SD resource async continuation failed: device={}", deviceId, e);
            finishSd(deviceId);
        }
    }

    private static DeviceResourceService.ObservedResourceView findObserved(DeviceResourcesView snapshot, String sha256) {
        if (snapshot == null || snapshot.items() == null) return null;
        return snapshot.items().stream().filter(item -> sha256.equals(item.sha256())).findFirst().orElse(null);
    }

    private static boolean matchesTarget(DeviceResourceService.ObservedResourceView item, SyncTarget target) {
        return item != null && item.type().equals(target.type()) && item.size() == target.size();
    }

    private static long backoff(int attempt) {
        long seconds = 2L << Math.min(4, Math.max(0, attempt));
        return Math.min(30_000, seconds * 1_000);
    }

    private static boolean supportsImport(CapabilitySchemaV2 schema) {
        if (schema == null || schema.events() == null) return false;
        return List.of(V2Names.STORAGE_STATUS_GET, V2Names.RESOURCE_INVENTORY_GET,
                        V2Names.RESOURCE_TRANSFER_BEGIN, V2Names.RESOURCE_TRANSFER_PROGRESS,
                        V2Names.RESOURCE_TRANSFER_COMMIT, V2Names.RESOURCE_TRANSFER_ABORT).stream()
                .allMatch(command -> schema.action(command) != null && schema.action(command).usableInRequest())
                && List.of(V2Names.STORAGE_STATUS_EVENT, V2Names.RESOURCE_INVENTORY_EVENT,
                        V2Names.RESOURCE_TRANSFER_STATE_EVENT).stream().allMatch(schema.events()::contains);
    }

    private static String newTransferId() {
        byte[] id = new byte[16]; RANDOM.nextBytes(id); return HexFormat.of().formatHex(id);
    }

    private static Long uint32(JsonNode value) {
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) return null;
        long number = value.longValue(); return number >= 0 && number <= 0xffff_ffffL ? number : null;
    }

    private static String string(Object value) {
        if (value instanceof JsonNode node) return node.isTextual() ? node.asText() : null;
        return value instanceof String text ? text : null;
    }

    private static long number(Object value, long fallback) {
        if (value instanceof Number number) return number.longValue();
        if (value instanceof JsonNode node && node.isIntegralNumber() && node.canConvertToLong()) return node.longValue();
        return fallback;
    }

    private static String rootMessage(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null) cause = cause.getCause();
        String message = cause.getMessage(); return message == null ? "unknown_error" : message;
    }

    @PreDestroy
    public void close() { retries.shutdownNow(); }

    private record AckResult(SdEventAwaiter.BlockAcknowledgement ack, Throwable error, int length) {}
}
