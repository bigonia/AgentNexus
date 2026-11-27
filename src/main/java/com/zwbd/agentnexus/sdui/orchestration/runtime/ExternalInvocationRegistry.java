package com.zwbd.agentnexus.sdui.orchestration.runtime;

import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessRunStore;
import com.zwbd.agentnexus.sdui.orchestration.run.StepSummary;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/** In-flight external invocation values and lifecycle, retained through deferred toggle recording. */
@Component
@Slf4j
public class ExternalInvocationRegistry {

    public record Key(String deviceId, String deploymentId, String flowKey) { }

    public enum State { WAITING_REPORT, CONTINUING, SUSPENDED, COMPLETED, CANCELLED, EXPIRED }

    public record Pending(Key key, String runId, String invocationId, Map<String, Object> values,
                          long createdAtMillis,
                          long expiresAtMillis,
                          CompletableFuture<Void> completed, AtomicReference<State> state) { }

    private final Map<Key, Pending> pending = new ConcurrentHashMap<>();
    private final BusinessRunStore runs;

    @Value("${sdui.v2.external-trigger-continuation-timeout-seconds:120}")
    private long continuationTimeoutSeconds = 120L;

    @Value("${sdui.v2.external-trigger-late-report-grace-ms:120000}")
    private long lateReportGraceMs = 120_000L;

    public ExternalInvocationRegistry(BusinessRunStore runs) {
        this.runs = runs;
    }

    public Optional<Pending> register(String deviceId, String deploymentId, String flowKey,
                                     String runId, String invocationId, Map<String, Object> values) {
        Key key = new Key(deviceId, deploymentId, flowKey);
        long createdAt = System.currentTimeMillis();
        Pending candidate = new Pending(key, runId, invocationId,
                immutableValues(values), createdAt, expiryAt(createdAt),
                new CompletableFuture<>(),
                new AtomicReference<>(State.WAITING_REPORT));
        if (pending.putIfAbsent(key, candidate) != null) return Optional.empty();
        try {
            runs.awaitExternalReport(runId, deviceId, candidate.createdAtMillis(), candidate.values());
            return Optional.of(candidate);
        } catch (RuntimeException failure) {
            pending.remove(key, candidate);
            candidate.completed().completeExceptionally(failure);
            throw failure;
        }
    }

    public Optional<Pending> restore(String deviceId, String deploymentId, String flowKey,
                                     String runId, String invocationId, long createdAtMillis,
                                     Map<String, Object> values) {
        Key key = new Key(deviceId, deploymentId, flowKey);
        Pending restored = new Pending(key, runId, invocationId,
                immutableValues(values), createdAtMillis, expiryAt(createdAtMillis),
                new CompletableFuture<>(), new AtomicReference<>(State.WAITING_REPORT));
        return Optional.ofNullable(pending.putIfAbsent(key, restored)).isPresent()
                ? Optional.empty() : Optional.of(restored);
    }

    public Optional<Pending> find(String deviceId, String deploymentId, String flowKey) {
        return Optional.ofNullable(pending.get(new Key(deviceId, deploymentId, flowKey)));
    }

    /** Atomically gives the one matching terminal report ownership of this continuation. */
    public boolean beginContinuation(Pending invocation) {
        if (invocation == null) return false;
        if (System.currentTimeMillis() >= invocation.expiresAtMillis()) {
            expire(invocation, "external_report_timeout");
            return false;
        }
        boolean waitingReport = invocation.state().compareAndSet(State.WAITING_REPORT, State.CONTINUING);
        boolean claimed = waitingReport || invocation.state().compareAndSet(State.SUSPENDED, State.CONTINUING);
        if (!claimed) return false;
        if (!waitingReport) return true;
        try {
            runs.clearContinuation(invocation.runId(), invocation.key().deviceId());
            return true;
        } catch (RuntimeException failure) {
            invocation.state().compareAndSet(State.CONTINUING, State.WAITING_REPORT);
            log.error("外部触发报告已到达，但无法持久化续接认领: run={}, device={}", invocation.runId(),
                    invocation.key().deviceId(), failure);
            return false;
        }
    }

    /** Releases same-device external callers while retaining the original invocation for a later toggle. */
    public boolean suspendAfterRecordingTimeout(Pending invocation) {
        if (invocation == null || !invocation.state().compareAndSet(State.CONTINUING, State.SUSPENDED)) {
            return false;
        }
        invocation.completed().complete(null);
        return true;
    }

    public void complete(Pending invocation) {
        if (invocation != null) {
            if (invocation.state().compareAndSet(State.CONTINUING, State.COMPLETED)
                    || invocation.state().compareAndSet(State.SUSPENDED, State.COMPLETED)) {
                pending.remove(invocation.key(), invocation);
                invocation.completed().complete(null);
            }
        }
    }

    public void cancel(Pending invocation, Throwable error) {
        if (invocation != null) {
            if (invocation.state().compareAndSet(State.WAITING_REPORT, State.CANCELLED)) {
                pending.remove(invocation.key(), invocation);
                if (error == null) {
                    invocation.completed().complete(null);
                } else {
                    invocation.completed().completeExceptionally(error);
                }
            }
        }
    }

    /** Drop process-local waiters during graceful shutdown while leaving the persisted run resumable. */
    public void abandonForRestart(Pending invocation) {
        if (invocation == null || !pending.remove(invocation.key(), invocation)) return;
        invocation.state().set(State.CANCELLED);
        invocation.completed().complete(null);
    }

    /** Expires an unclaimed external report and finalizes its formerly running business record. */
    public boolean expire(Pending invocation, String reason) {
        if (invocation == null || !invocation.state().compareAndSet(State.WAITING_REPORT, State.EXPIRED)) {
            return false;
        }
        pending.remove(invocation.key(), invocation);
        String error = reason == null || reason.isBlank() ? "external_report_timeout" : reason;
        try {
            runs.complete(invocation.runId(), invocation.key().deviceId(), BusinessRunStore.STATUS_FAILED,
                    0, "platform.interaction.report", error, java.util.List.of(
                            new StepSummary(0, "platform.interaction.report", invocation.key().deviceId(),
                                    "failed", Map.<String, Object>of("error", error), error)));
        } catch (RuntimeException persistenceFailure) {
            log.error("外部触发上报超时，但执行记录未能写入失败终态: run={}, device={}, error={}",
                    invocation.runId(), invocation.key().deviceId(), persistenceFailure.getMessage(),
                    persistenceFailure);
        } finally {
            invocation.completed().completeExceptionally(new java.util.concurrent.TimeoutException(error));
        }
        return true;
    }

    @org.springframework.context.event.EventListener
    public void onBusinessInstanceRemoved(
            com.zwbd.agentnexus.sdui.v2.business.BusinessInstanceRemovedEvent event) {
        if (event == null || event.deviceId() == null || event.deploymentId() == null) return;
        pending.values().stream()
                .filter(invocation -> event.deviceId().equals(invocation.key().deviceId())
                        && event.deploymentId().equals(invocation.key().deploymentId()))
                .toList()
                .forEach(invocation -> {
                    String error = "deployment_removed_before_external_report";
                    if (!invocation.state().compareAndSet(State.WAITING_REPORT, State.CANCELLED)) return;
                    pending.remove(invocation.key(), invocation);
                    try {
                        runs.complete(invocation.runId(), invocation.key().deviceId(),
                                BusinessRunStore.STATUS_FAILED, 0, "platform.trigger", error,
                                java.util.List.of(new StepSummary(0, "platform.trigger",
                                        invocation.key().deviceId(), "failed", Map.of("deploymentRemoved", true), error)));
                    } finally {
                        invocation.completed().completeExceptionally(
                                new IllegalStateException(error));
                    }
                });
    }

    @Scheduled(fixedDelayString = "${sdui.v2.external-trigger-expiration-scan-ms:1000}")
    public void expirePersistedWaits() {
        long maxAgeMillis = Math.max(1_000L, continuationTimeoutSeconds * 1000L + lateReportGraceMs);
        int expired = runs.expireExternalReportWaitsBefore(System.currentTimeMillis() - maxAgeMillis, 100);
        if (expired > 0) log.info("过期外部报告等待已收敛: count={}", expired);
    }

    private long expiryAt(long createdAtMillis) {
        long maxAgeMillis = Math.max(1_000L, continuationTimeoutSeconds * 1000L + lateReportGraceMs);
        return createdAtMillis + maxAgeMillis;
    }

    private static Map<String, Object> immutableValues(Map<String, Object> values) {
        return Collections.unmodifiableMap(values == null ? new LinkedHashMap<>() : new LinkedHashMap<>(values));
    }
}
