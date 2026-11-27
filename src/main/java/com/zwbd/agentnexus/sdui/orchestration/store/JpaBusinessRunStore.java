package com.zwbd.agentnexus.sdui.orchestration.store;

import com.zwbd.agentnexus.sdui.orchestration.entity.BusinessRunEntity;
import com.zwbd.agentnexus.sdui.orchestration.run.StepSummary;
import com.zwbd.agentnexus.sdui.orchestration.repo.BusinessRunRepository;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantTransactions;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessRunStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import jakarta.persistence.EntityManager;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 执行记录的 JPA 实现（R9 / R18）。
 *
 * <h2>为什么设备方法用 {@code DeviceTenantTransactions}</h2>
 * <p>本表是租户表，但它的键是 {@code deviceId}，写入方是**设备消息线程**——那个线程没有租户，
 * 会退化成 {@code default}（见 {@code DeviceTenantScope}）。后果不是报错，而是静默串租户：
 * 执行记录写进了 {@code default}，而编者按用户查自己的运行记录永远查不到，界面显示"没有执行记录"，
 * 设备侧却一切正常。</p>
 *
 * <p>租户解析和上下文安装必须发生在事务/EntityManager 创建前。统一执行器先按设备解析归属，
 * 设置线程上下文，再开事务；存储调用方不需要自行维持这个顺序。口径收在一处，才不会有第二处。
 * 代价是：以 HTTP 身份查别人的设备记录时，结果按设备归属过滤——对执行记录而言这正是想要的语义。</p>
 *
 * <h2>为什么 {@code begin} 用 {@code saveAndFlush}</h2>
 * <p>返回的记录要带上库生成的 id 与 {@code startedAt}（{@code @CreationTimestamp} 在 flush 时才赋值）。
 * 运行时立刻需要用这个 id 去补终态，读不到就等于这条记录永远停在 {@code running}。</p>
 */
@Slf4j
@Component
public class JpaBusinessRunStore implements BusinessRunStore {

    private final BusinessRunRepository runs;
    private final DeviceTenantTransactions deviceTransactions;
    private final EntityManager entityManager;

    public JpaBusinessRunStore(BusinessRunRepository runs, DeviceTenantTransactions deviceTransactions,
                               EntityManager entityManager) {
        this.runs = runs;
        this.deviceTransactions = deviceTransactions;
        this.entityManager = entityManager;
    }

    @Override
    public Run begin(String businessId,
                     String deploymentId,
                                          String deviceId,
                     String flowKey,
                     String triggerSource,
                     String invocationId) {
        return deviceTransactions.execute(deviceId, () -> {
            BusinessRunEntity entity = new BusinessRunEntity();
            entity.setBusinessId(businessId);
            entity.setDeploymentId(deploymentId);
                entity.setDeviceId(deviceId);
            entity.setFlowKey(flowKey);
            entity.setTriggerSource(triggerSource);
            entity.setInvocationId(invocationId);
            entity.setStatus(STATUS_RUNNING);
            entity.setStepSummaries(new LinkedHashMap<>());
            runs.saveAndFlush(entity);
            log.debug("执行记录已开始: run={}, device={}, flow={}, trigger={}, deployment={}",
                    entity.getId(), deviceId, flowKey, triggerSource, deploymentId);
            return toRun(entity);
        });
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Run> find(String runId) {
        if (runId == null || runId.isBlank()) {
            return Optional.empty();
        }
        return runs.findById(runId).map(JpaBusinessRunStore::toRun);
    }

    @Override
    public Optional<Run> findByInvocationId(String deviceId, String invocationId) {
        if (deviceId == null || deviceId.isBlank() || invocationId == null || invocationId.isBlank()) {
            return Optional.empty();
        }
        return deviceTransactions.executeReadOnly(deviceId, () -> runs
                .findFirstByDeviceIdAndInvocationIdOrderByStartedAtAsc(deviceId, invocationId)
                .map(entity -> {
                    // An HTTP request may still have an Open-EntityManager-in-View context containing
                    // the running row loaded by begin(). Refresh it because the terminal continuation
                    // is completed on another thread and transaction.
                    entityManager.refresh(entity);
                    return toRun(entity);
                }));
    }

    @Override
    public Optional<SuspendedContinuation> findSuspendedContinuation(String deviceId, String deploymentId,
                                                                      String flowKey) {
        if (deviceId == null || deploymentId == null || flowKey == null) return Optional.empty();
        return deviceTransactions.executeReadOnly(deviceId, () -> runs
                .findFirstByDeviceIdAndDeploymentIdAndFlowKeyAndStatusAndContinuationKindOrderByStartedAtDesc(
                        deviceId, deploymentId, flowKey, STATUS_PASSED, "RECORDING")
                .map(entity -> {
                    entityManager.refresh(entity);
                    if (entity.getContinuationCreatedAtMillis() == null) return null;
                    return continuation(entity);
                }));
    }

    @Override
    public List<SuspendedContinuation> findSuspendedContinuationsOfDevice(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) return List.of();
        return deviceTransactions.executeReadOnly(deviceId, () -> runs
                .findByDeviceIdAndStatusAndContinuationKindOrderByStartedAtAsc(deviceId, STATUS_PASSED, "RECORDING")
                .stream().map(entity -> {
                    entityManager.refresh(entity);
                    return entity.getContinuationCreatedAtMillis() == null ? null : continuation(entity);
                }).filter(java.util.Objects::nonNull).toList());
    }

    @Override
    public List<SuspendedContinuation> findExternalReportWaitsOfDevice(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) return List.of();
        return deviceTransactions.executeReadOnly(deviceId, () -> runs
                .findByDeviceIdAndStatusAndContinuationKindOrderByStartedAtAsc(deviceId, STATUS_RUNNING,
                        "EXTERNAL_REPORT")
                .stream().map(entity -> {
                    entityManager.refresh(entity);
                    return entity.getContinuationCreatedAtMillis() == null ? null : continuation(entity);
                }).filter(java.util.Objects::nonNull).toList());
    }

    @Override
    public List<Run> findInterruptedRunsOfDevice(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) return List.of();
        return deviceTransactions.executeReadOnly(deviceId, () -> runs
                .findByDeviceIdAndStatusAndContinuationKindIsNullOrderByStartedAtDesc(deviceId, STATUS_RUNNING)
                .stream().map(entity -> {
                    entityManager.refresh(entity);
                    return toRun(entity);
                }).toList());
    }

    @Override
    public void suspend(String runId, String deviceId, int position, long createdAtMillis,
                        List<StepSummary> stepSummaries) {
        if (runId == null || deviceId == null) return;
        deviceTransactions.execute(deviceId, () -> runs.findById(runId).ifPresent(entity -> {
            entity.setStatus(STATUS_PASSED);
            entity.setCompletedAt(LocalDateTime.now());
            entity.setContinuationPosition(position);
            entity.setContinuationCreatedAtMillis(createdAtMillis);
            entity.setContinuationKind("RECORDING");
            entity.setContinuationValues(new LinkedHashMap<>());
            entity.setStepSummaries(stepSummariesToJson(stepSummaries == null ? List.of() : stepSummaries));
            runs.saveAndFlush(entity);
        }));
    }

    @Override
    public void awaitExternalReport(String runId, String deviceId, long createdAtMillis,
                                    Map<String, Object> values) {
        if (runId == null || deviceId == null) return;
        deviceTransactions.execute(deviceId, () -> runs.findById(runId).ifPresent(entity -> {
            if (!STATUS_RUNNING.equals(entity.getStatus())) return;
            entity.setContinuationPosition(null);
            entity.setContinuationCreatedAtMillis(createdAtMillis);
            entity.setContinuationKind("EXTERNAL_REPORT");
            entity.setContinuationValues(values == null ? new LinkedHashMap<>() : new LinkedHashMap<>(values));
            runs.saveAndFlush(entity);
        }));
    }

    @Override
    public void clearContinuation(String runId, String deviceId) {
        if (runId == null || deviceId == null) return;
        deviceTransactions.execute(deviceId, () -> runs.findById(runId).ifPresent(entity -> {
            entity.setContinuationPosition(null);
            entity.setContinuationCreatedAtMillis(null);
            entity.setContinuationKind(null);
            entity.setContinuationValues(new LinkedHashMap<>());
            runs.saveAndFlush(entity);
        }));
    }

    @Override
    public int expireExternalReportWaitsBefore(long cutoffMillis, int limit) {
        if (limit <= 0) return 0;
        List<Object[]> expired = runs.findExpiredExternalReportWaitIdentities(cutoffMillis, limit);
        int completed = 0;
        for (Object[] identity : expired) {
            if (identity == null || identity.length < 2 || identity[0] == null || identity[1] == null) continue;
            String runId = String.valueOf(identity[0]);
            String deviceId = String.valueOf(identity[1]);
            boolean[] updated = {false};
            deviceTransactions.execute(deviceId, () -> runs.findById(runId).ifPresent(entity -> {
                if (!STATUS_RUNNING.equals(entity.getStatus())
                        || !"EXTERNAL_REPORT".equals(entity.getContinuationKind())
                        || entity.getContinuationCreatedAtMillis() == null
                        || entity.getContinuationCreatedAtMillis() >= cutoffMillis) return;
                String error = "external_report_timeout";
                entity.setStatus(STATUS_FAILED);
                entity.setStoppedAtIndex(0);
                entity.setStoppedAtAction("platform.interaction.report");
                entity.setError(error);
                entity.setStepSummaries(stepSummariesToJson(List.of(new StepSummary(0,
                        "platform.interaction.report", deviceId, "failed",
                        Map.of("error", error, "expiredAfterRestart", true), error))));
                entity.setCompletedAt(LocalDateTime.now());
                entity.setContinuationPosition(null);
                entity.setContinuationCreatedAtMillis(null);
                entity.setContinuationKind(null);
                entity.setContinuationValues(new LinkedHashMap<>());
                runs.save(entity);
                updated[0] = true;
            }));
            if (updated[0]) completed++;
        }
        return completed;
    }

    @Override
    public void complete(String runId,
                         String deviceId,
                         String status,
                         Integer stoppedAtIndex,
                         String stoppedAtAction,
                         String error,
                         List<StepSummary> stepSummaries) {
        if (runId == null || runId.isBlank() || deviceId == null || deviceId.isBlank()) {
            return;
        }
        if (STATUS_RUNNING.equals(status)) {
            // 终态写 running 会让这条记录永远像"还在跑"，而它其实已经不会再被推动了
            log.warn("拒绝把执行记录补成 running（那不是终态）: run={}", runId);
            return;
        }
        // 先建立租户再读取：否则设备线程（无租户）查不到自己刚写下的那行
        deviceTransactions.execute(deviceId, () -> runs.findById(runId).ifPresent(entity -> {
            if (entity.getCompletedAt() != null) {
                // A completed recording-start operation remains completed when its retained session expires.
                entity.setContinuationPosition(null);
                entity.setContinuationCreatedAtMillis(null);
                entity.setContinuationKind(null);
                entity.setContinuationValues(new LinkedHashMap<>());
                runs.save(entity);
                return;
            }
            entity.setStatus(status);
            entity.setStoppedAtIndex(stoppedAtIndex);
            entity.setStoppedAtAction(stoppedAtAction);
            entity.setError(error);
            if (stepSummaries != null) {
                entity.setStepSummaries(stepSummariesToJson(stepSummaries));
            }
            // A failure can occur before dispatch (for example, the loop guard), or while
            // cancelling a previously successful recording step. Persist the stopping fact
            // together with the terminal status so history always contains its failed step.
            if (STATUS_FAILED.equals(status) && stoppedAtIndex != null && stoppedAtAction != null) {
                Map<String, StepSummary> summaries = new LinkedHashMap<>(entity.getStepSummaries());
                String key = String.valueOf(stoppedAtIndex);
                StepSummary stopped = summaries.get(key);
                if (stopped == null || !"failed".equals(stopped.status())
                        || !stoppedAtAction.equals(stopped.action())) {
                    summaries.put(key, new StepSummary(stoppedAtIndex, stoppedAtAction,
                            stopped == null ? null : stopped.target(), "failed",
                            stopped == null ? Map.of() : stopped.detail(), error));
                    entity.setStepSummaries(summaries);
                }
            }
            entity.setCompletedAt(LocalDateTime.now());
            entity.setContinuationPosition(null);
            entity.setContinuationCreatedAtMillis(null);
            entity.setContinuationKind(null);
            entity.setContinuationValues(new LinkedHashMap<>());
            runs.save(entity);
            log.debug("执行记录已终结: run={}, status={}, stoppedAt={}, error={}",
                    runId, status, stoppedAtIndex, error);
        }));
    }

    @Override
    public List<Run> recentOfDevice(String deviceId, int limit) {
        if (deviceId == null || deviceId.isBlank() || limit <= 0) {
            return List.of();
        }
        return deviceTransactions.executeReadOnly(deviceId, () -> {
            List<Run> result = new ArrayList<>();
            for (BusinessRunEntity entity
                    : runs.findByDeviceIdOrderByStartedAtDesc(deviceId, PageRequest.of(0, limit))) {
                result.add(toRun(entity));
            }
            return result;
        });
    }

    @Override
    @Transactional(readOnly = true)
    public List<Run> recentOfDeployment(String deploymentId, int limit) {
        return runs.findByDeploymentIdOrderByStartedAtDesc(deploymentId, PageRequest.of(0, limit))
                .stream().map(JpaBusinessRunStore::toRun).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public RunPage pageOfDeployment(String deploymentId, int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("run page must be non-negative and size must be 1..100");
        var result = runs.findAllByDeploymentIdOrderByStartedAtDesc(deploymentId, PageRequest.of(page, size));
        return new RunPage(result.getContent().stream().map(JpaBusinessRunStore::toRun).toList(), page, size, result.getTotalElements());
    }

    @Override
    @Transactional
    public int purgeCompletedBefore(LocalDateTime cutoff) {
        if (cutoff == null) {
            return 0;
        }
        int removed = runs.deleteCompletedBefore(cutoff);
        if (removed > 0) {
            log.info("执行记录清理: 删除 {} 条终态记录（早于 {}）", removed, cutoff);
        }
        return removed;
    }

    @Override
    @Transactional
    public int purgeAllCompletedBefore(LocalDateTime cutoff) {
        if (cutoff == null) {
            return 0;
        }
        int removed = runs.deleteAllTenantsCompletedBefore(cutoff);
        if (removed > 0) {
            log.info("执行记录保留清理: 删除 {} 条跨租户终态记录（早于 {}）", removed, cutoff);
        }
        return removed;
    }

    private static Run toRun(BusinessRunEntity entity) {
        List<StepSummary> summaries = stepSummariesFromJson(entity.getStepSummaries());
        return new Run(
                entity.getId(),
                entity.getBusinessId(),
                entity.getDeploymentId(),
                entity.getDeviceId(),
                entity.getFlowKey(),
                entity.getTriggerSource(),
                entity.getInvocationId(),
                entity.getStatus(),
                entity.getStoppedAtIndex(),
                entity.getStoppedAtAction(),
                entity.getError(),
                summaries,
                entity.getStartedAt(),
                entity.getCompletedAt());
    }

    private static SuspendedContinuation continuation(BusinessRunEntity entity) {
        return new SuspendedContinuation(toRun(entity), entity.getContinuationKind(),
                entity.getContinuationPosition() == null ? -1 : entity.getContinuationPosition(),
                entity.getContinuationCreatedAtMillis(), entity.getContinuationValues() == null
                ? Map.of() : Map.copyOf(entity.getContinuationValues()));
    }

    static Map<String, StepSummary> stepSummariesToJson(List<StepSummary> summaries) {
        Map<String, StepSummary> encoded = new LinkedHashMap<>();
        for (StepSummary summary : summaries) {
            encoded.put(String.valueOf(summary.index()), summary);
        }
        return encoded;
    }

    static List<StepSummary> stepSummariesFromJson(Map<String, StepSummary> raw) {
        if (raw == null || raw.isEmpty()) return List.of();
        return raw.values().stream().sorted(java.util.Comparator.comparingInt(StepSummary::index)).toList();
    }
}
