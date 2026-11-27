package com.zwbd.agentnexus.sdui.resource.sync;

import com.zwbd.agentnexus.sdui.resource.sync.persistence.ResourceSyncJobEntity;
import com.zwbd.agentnexus.sdui.resource.sync.persistence.ResourceSyncJobRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/** Transactional job state transitions; no transaction is held while waiting for a device. */
@Service
@RequiredArgsConstructor
public class ResourceSyncJobService {
    private final ResourceSyncJobRepository jobs;
    private final ReentrantLock[] cancellationGates = java.util.stream.IntStream.range(0, 64)
            .mapToObj(ignored -> new ReentrantLock()).toArray(ReentrantLock[]::new);

    @Transactional
    public synchronized JobView ensureTransfer(String deviceId, String resourceId, String sha256, String type, long size) {
        List<ResourceSyncJobEntity> active = jobs.findActiveTransfer(deviceId, sha256);
        if (!active.isEmpty()) return view(active.get(0));
        ResourceSyncJobEntity job = new ResourceSyncJobEntity();
        job.setId(UUID.randomUUID().toString());
        job.setDeviceId(deviceId);
        job.setResourceId(resourceId);
        job.setKind("transfer");
        job.setParams(Map.of());
        job.setSha256(sha256);
        job.setType(type);
        job.setSize(size);
        job.setState("queued");
        job.setPhase("begin");
        job.setAttempt(0);
        job.setUpdatedAt(LocalDateTime.now());
        return view(jobs.saveAndFlush(job));
    }

    @Transactional(readOnly = true)
    public Optional<JobView> find(String id) { return jobs.findById(id).map(ResourceSyncJobService::view); }

    @Transactional
    public void deleteTerminalTransfer(String deviceId, String id) {
        ResourceSyncJobEntity job = jobs.findByIdForUpdate(id)
                .filter(found -> deviceId.equals(found.getDeviceId()) && "transfer".equals(found.getKind()))
                .orElseThrow(() -> new IllegalArgumentException("resource job not found"));
        if (!List.of("failed", "cancelled", "succeeded").contains(job.getState()) || job.isCleanupPending()) {
            throw new IllegalStateException("job is active or awaiting terminal cleanup");
        }
        jobs.delete(job);
    }

    /** Serializes the final cancellation check with block dispatch and persisted cancellation requests. */
    @Transactional
    public <T> Optional<T> dispatchIfNotCancelled(String id, Supplier<T> dispatch) {
        ReentrantLock gate = gate(id);
        gate.lock();
        boolean releaseAfterCompletion = holdGateUntilTransactionCompletes(gate);
        try {
            ResourceSyncJobEntity job = jobs.findByIdForUpdate(id).orElse(null);
            if (job == null || job.isCancelRequested() || "cancelling".equals(job.getState())) return Optional.empty();
            return Optional.ofNullable(dispatch.get());
        } finally {
            if (!releaseAfterCompletion) gate.unlock();
        }
    }

    @Transactional
    public JobView createPlayback(String deviceId, String sha256, long size, long generation,
                                  String resourceId, String requestId) {
        jobs.findTop10ByDeviceIdAndKindAndStateInOrderByCreatedAtDesc(deviceId, "consume",
                        List.of("queued", "running", "paused", "cancelling"))
                .forEach(active -> {
                    active.setState("cancelled");
                    active.setLastError("superseded_by_new_playback");
                    java.util.Map<String, Object> params = new java.util.LinkedHashMap<>(active.getParams());
                    params.put("playbackState", "superseded");
                    params.put("playbackError", "playback_replaced");
                    active.setParams(params);
                    active.setLeaseUntil(null);
                    active.setNextAttemptAt(null);
                    active.setUpdatedAt(LocalDateTime.now());
                });
        ResourceSyncJobEntity job = new ResourceSyncJobEntity();
        job.setId(UUID.randomUUID().toString());
        job.setDeviceId(deviceId);
        job.setKind("consume");
        job.setParams(Map.of("operation", "audio.resource.play",
                "originRequestId", requestId, "playbackState", "accepted"));
        job.setResourceId(resourceId);
        job.setSha256(sha256);
        job.setType("pcm_s16le");
        job.setSize(size);
        job.setState("running");
        job.setPhase("accepted");
        job.setConnectionGeneration(generation);
        job.setAttempt(0);
        job.setUpdatedAt(LocalDateTime.now());
        return view(jobs.saveAndFlush(job));
    }

    @Transactional
    public Optional<JobView> finishPlayback(String id, String state, String playbackState, String error) {
        ResourceSyncJobEntity job = jobs.findByIdForUpdate(id).orElse(null);
        if (job == null || !"consume".equals(job.getKind())
                || !List.of("queued", "running", "paused", "cancelling").contains(job.getState())) return Optional.empty();
        if (!List.of("succeeded", "failed", "cancelled", "paused", "running").contains(state)) {
            throw new IllegalArgumentException("invalid playback job state");
        }
        job.setState(state);
        java.util.Map<String, Object> params = new java.util.LinkedHashMap<>(job.getParams());
        params.put("playbackState", playbackState);
        params.put("playbackError", error);
        job.setParams(params);
        job.setPhase(state);
        job.setLastError(error == null ? null : truncate(error));
        job.setLeaseUntil(null);
        job.setNextAttemptAt("paused".equals(state) ? LocalDateTime.now().plusSeconds(5) : null);
        job.setUpdatedAt(LocalDateTime.now());
        return Optional.of(view(jobs.save(job)));
    }

    @Transactional(readOnly = true)
    public Optional<JobView> findPlaybackByRequest(String deviceId, String requestId) {
        return jobs.findTop10ByDeviceIdAndKindAndStateInOrderByCreatedAtDesc(deviceId, "consume",
                        List.of("queued", "running", "paused", "cancelling", "succeeded", "failed", "cancelled"))
                .stream().filter(job -> requestId.equals(job.getParams().get("originRequestId")))
                .findFirst().map(ResourceSyncJobService::view);
    }

    @Transactional(readOnly = true)
    public Optional<JobView> latestActivePlayback(String deviceId) {
        return jobs.findTop10ByDeviceIdAndKindAndStateInOrderByCreatedAtDesc(deviceId, "consume",
                List.of("queued", "running", "paused", "cancelling")).stream().findFirst().map(ResourceSyncJobService::view);
    }

    @Transactional
    public void recoverPlaybacksForDevice(String deviceId) {
        jobs.findTop10ByDeviceIdAndKindAndStateInOrderByCreatedAtDesc(deviceId, "consume", List.of("running"))
                .forEach(job -> {
                    job.setState("paused");
                    job.setPhase("status_recovery");
                    job.setConnectionGeneration(null);
                    job.setLeaseUntil(null);
                    job.setNextAttemptAt(LocalDateTime.now());
                    job.setLastError("playback_status_recovery");
                    java.util.Map<String, Object> params = new java.util.LinkedHashMap<>(job.getParams());
                    params.put("playbackState", "unknown");
                    params.put("playbackError", "playback_status_recovery");
                    job.setParams(params);
                    job.setUpdatedAt(LocalDateTime.now());
                });
    }

    @Transactional(readOnly = true)
    public List<JobView> listForDevice(String deviceId) {
        return jobs.findByDeviceIdOrderByCreatedAtDesc(deviceId).stream().map(ResourceSyncJobService::view).toList();
    }

    @Transactional(readOnly = true)
    public Optional<JobView> activeTransfer(String deviceId, String sha256) {
        return jobs.findActiveTransfer(deviceId, sha256).stream().findFirst().map(ResourceSyncJobService::view);
    }

    @Transactional
    public Optional<JobView> claim(String id, long generation, long leaseMs) {
        ResourceSyncJobEntity job = jobs.findByIdForUpdate(id).orElse(null);
        if (job == null || !List.of("queued", "paused", "cancelling").contains(job.getState())) return Optional.empty();
        if (job.getNextAttemptAt() != null && job.getNextAttemptAt().isAfter(LocalDateTime.now())) return Optional.empty();
        job.setState("running");
        job.setConnectionGeneration(generation);
        job.setLeaseUntil(LocalDateTime.now().plusNanos(Math.multiplyExact(leaseMs, 1_000_000)));
        job.setNextAttemptAt(null);
        job.setLastError(null);
        job.setUpdatedAt(LocalDateTime.now());
        return Optional.of(view(jobs.save(job)));
    }

    @Transactional
    public Optional<JobView> phase(String id, String phase, Long safeOffset, String transferId, long leaseMs) {
        ResourceSyncJobEntity job = running(id);
        if (job == null) return Optional.empty();
        job.setPhase(phase);
        if (safeOffset != null) {
            if (job.getSafeOffset() == null || safeOffset > job.getSafeOffset()) job.setAttempt(0);
            job.setSafeOffset(safeOffset);
        }
        if (transferId != null) job.setTransferId(transferId);
        if ("transfer".equals(job.getKind())) job.setCleanupPending(true);
        job.setLeaseUntil(LocalDateTime.now().plusNanos(Math.multiplyExact(leaseMs, 1_000_000)));
        job.setUpdatedAt(LocalDateTime.now());
        return Optional.of(view(jobs.save(job)));
    }

    @Transactional
    public Optional<JobView> param(String id, String name, Object value) {
        ResourceSyncJobEntity job = running(id);
        if (job == null) return Optional.empty();
        java.util.Map<String, Object> params = new java.util.LinkedHashMap<>(job.getParams());
        params.put(name, value);
        job.setParams(params);
        job.setUpdatedAt(LocalDateTime.now());
        return Optional.of(view(jobs.save(job)));
    }

    @Transactional
    public Optional<JobView> waiting(String id, String phase, String error, long delayMs) {
        ResourceSyncJobEntity job = running(id);
        if (job == null) return Optional.empty();
        boolean cancelling = job.isCancelRequested();
        job.setState(cancelling ? "cancelling" : "paused");
        job.setPhase(phase);
        if (!cancelling) job.setAttempt(job.getAttempt() + 1);
        job.setNextAttemptAt(LocalDateTime.now().plusNanos(Math.multiplyExact(delayMs, 1_000_000)));
        job.setLeaseUntil(null);
        job.setLastError(truncate(error));
        job.setUpdatedAt(LocalDateTime.now());
        return Optional.of(view(jobs.save(job)));
    }

    @Transactional
    public Optional<JobView> pausedOffline(String id, String phase, String error, long delayMs) {
        ResourceSyncJobEntity job = running(id);
        if (job == null) return Optional.empty();
        boolean cancelling = job.isCancelRequested();
        job.setState(cancelling ? "cancelling" : "paused");
        job.setPhase(phase);
        job.setNextAttemptAt(LocalDateTime.now().plusNanos(Math.multiplyExact(delayMs, 1_000_000)));
        job.setLeaseUntil(null);
        job.setLastError(truncate(error));
        job.setUpdatedAt(LocalDateTime.now());
        return Optional.of(view(jobs.save(job)));
    }

    @Transactional
    public Optional<JobView> pauseForUser(String id, String phase, String error) {
        ResourceSyncJobEntity job = jobs.findByIdForUpdate(id).orElse(null);
        if (job == null || !List.of("running", "queued", "paused").contains(job.getState())
                || job.isCancelRequested()) return Optional.empty();
        job.setState("paused");
        job.setPhase(phase);
        job.setLeaseUntil(null);
        job.setNextAttemptAt(null);
        job.setLastError(truncate(error));
        job.setUpdatedAt(LocalDateTime.now());
        return Optional.of(view(jobs.save(job)));
    }

    @Transactional
    public Optional<JobView> finish(String id, boolean success, String error) {
        ResourceSyncJobEntity job = jobs.findByIdForUpdate(id).orElse(null);
        if (job == null || !List.of("running", "paused", "cancelling", "queued").contains(job.getState())) return Optional.empty();
        job.setState(success ? "succeeded" : "failed");
        job.setLeaseUntil(null);
        job.setNextAttemptAt(null);
        job.setLastError(success ? null : truncate(error));
        if (success) {
            job.setCleanupPending(false);
            job.setCancelRequested(false);
            java.util.Map<String, Object> params = new java.util.LinkedHashMap<>(job.getParams());
            job.setParams(params);
        }
        job.setUpdatedAt(LocalDateTime.now());
        return Optional.of(view(jobs.save(job)));
    }

    @Transactional
    public Optional<JobView> completeImport(String id) {
        ResourceSyncJobEntity job = jobs.findByIdForUpdate(id).orElse(null);
        if (job == null || !"transfer".equals(job.getKind())
                || !List.of("running", "paused", "cancelling", "queued").contains(job.getState())) {
            return Optional.empty();
        }
        boolean cancellationRequested = job.isCancelRequested();
        job.setState("succeeded");
        job.setPhase("complete");
        job.setSafeOffset(job.getSize());
        job.setLeaseUntil(null);
        job.setNextAttemptAt(null);
        job.setCancelRequested(false);
        job.setCleanupPending(false);
        job.setLastError(null);
        if (cancellationRequested) {
            java.util.Map<String, Object> params = new java.util.LinkedHashMap<>(job.getParams());
            params.remove("cleanupForError");
            params.put("cancelOutcome", "import_completed_before_cancel");
            job.setParams(params);
        }
        job.setUpdatedAt(LocalDateTime.now());
        return Optional.of(view(jobs.save(job)));
    }

    @Transactional
    public void completionRefreshWarning(String id, String warning) {
        ResourceSyncJobEntity job = jobs.findByIdForUpdate(id).orElse(null);
        if (job == null || !"transfer".equals(job.getKind()) || !"succeeded".equals(job.getState())) return;
        job.setLastError(truncate(warning));
        job.setUpdatedAt(LocalDateTime.now());
        jobs.save(job);
    }

    @Transactional
    public Optional<JobView> cancel(String id) {
        ResourceSyncJobEntity job = jobs.findByIdForUpdate(id).orElse(null);
        if (job == null || List.of("succeeded", "failed", "cancelled").contains(job.getState())) return Optional.empty();
        job.setState("cancelled");
        job.setLeaseUntil(null);
        job.setNextAttemptAt(null);
        job.setLastError("cancelled_by_user");
        job.setCancelRequested(false);
        job.setCleanupPending(false);
        job.setSafeOffset(null);
        java.util.Map<String, Object> params = new java.util.LinkedHashMap<>(job.getParams());
        params.remove("cancelRequested");
        params.remove("cleanupForError");
        params.put("cancelOutcome", "cancelled_and_cleaned");
        job.setParams(params);
        job.setUpdatedAt(LocalDateTime.now());
        return Optional.of(view(jobs.save(job)));
    }

    @Transactional
    public Optional<JobView> requestCancellation(String id, long generation, long leaseMs) {
        ReentrantLock gate = gate(id);
        gate.lock();
        boolean releaseAfterCompletion = holdGateUntilTransactionCompletes(gate);
        try {
            ResourceSyncJobEntity job = jobs.findByIdForUpdate(id).orElse(null);
            if (job == null || List.of("succeeded", "failed", "cancelled").contains(job.getState())) {
                return Optional.empty();
            }
            job.setCancelRequested(true);
            job.setCleanupPending(true);
            boolean active = "running".equals(job.getState());
            job.setState("cancelling");
            job.setPhase("cancel_pending");
            job.setConnectionGeneration(generation);
            job.setLeaseUntil(active ? LocalDateTime.now().plusNanos(Math.multiplyExact(leaseMs, 1_000_000)) : null);
            // Keep cancellation due across process restarts; the in-process device gate prevents
            // this queued cleanup from running concurrently with the active worker.
            job.setNextAttemptAt(LocalDateTime.now());
            job.setUpdatedAt(LocalDateTime.now());
            return Optional.of(view(jobs.save(job)));
        } finally {
            if (!releaseAfterCompletion) gate.unlock();
        }
    }

    @Transactional
    public Optional<JobView> requestFailureCleanup(String id, String error) {
        ReentrantLock gate = gate(id);
        gate.lock();
        boolean releaseAfterCompletion = holdGateUntilTransactionCompletes(gate);
        try {
            ResourceSyncJobEntity job = jobs.findByIdForUpdate(id).orElse(null);
            if (job == null || List.of("succeeded", "failed", "cancelled").contains(job.getState())) {
                return Optional.empty();
            }
            java.util.Map<String, Object> params = new java.util.LinkedHashMap<>(job.getParams());
            params.put("cleanupForError", truncate(error));
            job.setParams(params);
            job.setCancelRequested(true);
            job.setCleanupPending(true);
            job.setState("cancelling");
            job.setPhase("cleaning");
            job.setNextAttemptAt(LocalDateTime.now());
            job.setUpdatedAt(LocalDateTime.now());
            return Optional.of(view(jobs.save(job)));
        } finally {
            if (!releaseAfterCompletion) gate.unlock();
        }
    }

    @Transactional
    public Optional<JobView> failAfterCleanup(String id, String error) {
        ResourceSyncJobEntity job = jobs.findByIdForUpdate(id).orElse(null);
        if (job == null || !List.of("running", "cancelling", "paused").contains(job.getState())) return Optional.empty();
        job.setState("failed");
        job.setCancelRequested(false);
        job.setCleanupPending(false);
        job.setLeaseUntil(null);
        job.setNextAttemptAt(null);
        job.setSafeOffset(null);
        job.setTransferId(null);
        job.setLastError(truncate(error));
        java.util.Map<String, Object> params = new java.util.LinkedHashMap<>(job.getParams());
        params.remove("cleanupForError");
        job.setParams(params);
        job.setUpdatedAt(LocalDateTime.now());
        return Optional.of(view(jobs.save(job)));
    }

    @Transactional
    public Optional<JobView> completedBeforeCancellation(String id) {
        ResourceSyncJobEntity job = jobs.findByIdForUpdate(id).orElse(null);
        if (job == null || !List.of("running", "cancelling", "paused").contains(job.getState())) return Optional.empty();
        job.setState("succeeded");
        job.setCancelRequested(false);
        job.setCleanupPending(false);
        job.setLeaseUntil(null);
        job.setNextAttemptAt(null);
        job.setSafeOffset(job.getSize());
        job.setLastError("cancel_raced_with_commit");
        java.util.Map<String, Object> params = new java.util.LinkedHashMap<>(job.getParams());
        params.remove("cleanupForError");
        params.put("cancelOutcome", "import_completed_before_cancel");
        job.setParams(params);
        job.setUpdatedAt(LocalDateTime.now());
        return Optional.of(view(jobs.save(job)));
    }

    @Transactional
    public Optional<JobView> retryFailed(String id) {
        ResourceSyncJobEntity job = jobs.findByIdForUpdate(id).orElse(null);
        if (job == null || !List.of("failed", "paused").contains(job.getState())) return Optional.empty();
        boolean hasPartialToRecover = job.isCleanupPending();
        job.setState("queued");
        job.setPhase("begin");
        job.setAttempt(0);
        if (!hasPartialToRecover) {
            job.setSafeOffset(null);
            job.setTransferId(null);
        }
        job.setNextAttemptAt(null);
        job.setLeaseUntil(null);
        job.setLastError(null);
        job.setCancelRequested(false);
        java.util.Map<String, Object> params = new java.util.LinkedHashMap<>(job.getParams());
        params.remove("commitRepairCount");
        params.remove("cancelOutcome");
        job.setParams(params);
        job.setUpdatedAt(LocalDateTime.now());
        return Optional.of(view(jobs.save(job)));
    }

    @Transactional
    public List<JobView> recoverExpiredLeases(String deviceId) {
        LocalDateTime now = LocalDateTime.now();
        List<ResourceSyncJobEntity> expired = jobs.findByDeviceIdAndStateAndLeaseUntilBefore(deviceId, "running", now);
        for (ResourceSyncJobEntity job : expired) {
            boolean cancelling = job.isCancelRequested();
            job.setState(cancelling ? "cancelling" : "paused");
            job.setNextAttemptAt(now);
            job.setLeaseUntil(null);
            job.setLastError("worker_lease_expired");
            job.setUpdatedAt(now);
        }
        return jobs.saveAll(expired).stream().map(ResourceSyncJobService::view).toList();
    }

    @Transactional(readOnly = true)
    public List<JobView> dueJobs(LocalDateTime now, int limit) {
        return jobs.findDue(now, org.springframework.data.domain.PageRequest.of(0, limit)).stream()
                .map(ResourceSyncJobService::view).toList();
    }

    private ResourceSyncJobEntity running(String id) {
        ResourceSyncJobEntity job = jobs.findByIdForUpdate(id).orElse(null);
        return job != null && "running".equals(job.getState()) ? job : null;
    }

    private ReentrantLock gate(String jobId) {
        return cancellationGates[Math.floorMod(jobId.hashCode(), cancellationGates.length)];
    }

    private static boolean holdGateUntilTransactionCompletes(ReentrantLock gate) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return false;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) { gate.unlock(); }
        });
        return true;
    }

    private static String truncate(String error) {
        if (error == null || error.isBlank()) return "unknown_error";
        return error.length() <= 256 ? error : error.substring(0, 256);
    }

    private static JobView view(ResourceSyncJobEntity job) {
        int progress = "succeeded".equals(job.getState()) ? 100
                : job.getSize() == null || job.getSize() <= 0 || job.getSafeOffset() == null ? 0
                : (int) Math.min(99, Math.max(0, job.getSafeOffset() * 100 / job.getSize()));
        return new JobView(job.getId(), job.getDeviceId(), job.getResourceId(), job.getKind(), job.getSha256(), job.getType(), job.getSize(),
                job.getState(), job.getPhase(), job.getSafeOffset(), job.getTransferId(), job.getAttempt(),
                job.getConnectionGeneration(), job.getParams(), job.getNextAttemptAt(), job.isCancelRequested(),
                job.isCleanupPending(), progress, (String) job.getParams().get("cancelOutcome"), job.getLastError(),
                job.getCreatedAt(), job.getUpdatedAt());
    }

    public record JobView(String jobId, String deviceId, String resourceId, String kind, String sha256, String type, Long size,
                          String state, String phase, Long safeOffset, String transferId, int attempt,
                          Long connectionGeneration, Map<String, Object> params, LocalDateTime nextAttemptAt,
                          boolean cancelRequested, boolean cleanupPending, int progressPercent,
                          String cancelOutcome, String error, LocalDateTime createdAt,
                          LocalDateTime updatedAt) {}
}
