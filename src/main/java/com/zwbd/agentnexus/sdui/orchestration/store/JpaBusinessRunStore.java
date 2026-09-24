package com.zwbd.agentnexus.sdui.orchestration.store;

import com.zwbd.agentnexus.sdui.orchestration.entity.BusinessRunEntity;
import com.zwbd.agentnexus.sdui.orchestration.repo.BusinessRunRepository;
import com.zwbd.agentnexus.sdui.v2.session.DeviceTenantContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 执行记录的 JPA 实现（R9 / R18）。
 *
 * <h2>为什么每个方法都包在 {@code deviceTenant.callWith} 里</h2>
 * <p>本表是租户表，但它的键是 {@code deviceId}，写入方是**设备消息线程**——那个线程没有租户，
 * 会退化成 {@code default}（见 {@code DeviceTenantContext}）。后果不是报错，而是静默串租户：
 * 执行记录写进了 {@code default}，而编者按用户查自己的运行记录永远查不到，界面显示"没有执行记录"，
 * 设备侧却一切正常。</p>
 *
 * <p>把这一步放在存储实现里、而不是要求每个调用方记得做，是因为调用方散落在运行时、调试接口、
 * 记录服务三处；只要有一处忘了，缺陷就只在设备线程上出现。口径收在一处，才不会有第二处。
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
    private final DeviceTenantContext deviceTenant;

    public JpaBusinessRunStore(BusinessRunRepository runs, DeviceTenantContext deviceTenant) {
        this.runs = runs;
        this.deviceTenant = deviceTenant;
    }

    @Override
    @Transactional
    public Run begin(String businessId,
                     String deploymentId,
                     int businessVersion,
                     String deviceId,
                     String flowKey,
                     String triggerSource,
                     String invocationId) {
        return deviceTenant.callWith(deviceId, () -> {
            BusinessRunEntity entity = new BusinessRunEntity();
            entity.setBusinessId(businessId);
            entity.setDeploymentId(deploymentId);
            entity.setBusinessVersion(businessVersion);
            entity.setDeviceId(deviceId);
            entity.setFlowKey(flowKey);
            entity.setTriggerSource(triggerSource);
            entity.setInvocationId(invocationId);
            entity.setStatus(STATUS_RUNNING);
            entity.setStepSummaries(new LinkedHashMap<>());
            runs.saveAndFlush(entity);
            log.info("执行记录已开始: run={}, device={}, flow={}, trigger={}, deployment={}",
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
    @Transactional(readOnly = true)
    public Optional<Run> findByInvocationId(String deviceId, String invocationId) {
        if (deviceId == null || deviceId.isBlank() || invocationId == null || invocationId.isBlank()) {
            return Optional.empty();
        }
        return deviceTenant.callWith(deviceId, () -> runs
                .findFirstByDeviceIdAndInvocationIdOrderByStartedAtAsc(deviceId, invocationId)
                .map(JpaBusinessRunStore::toRun));
    }

    @Override
    @Transactional
    public void complete(String runId,
                         String deviceId,
                         String status,
                         Integer stoppedAtIndex,
                         String stoppedAtAction,
                         String error,
                         Map<String, Object> stepSummaries) {
        if (runId == null || runId.isBlank() || deviceId == null || deviceId.isBlank()) {
            return;
        }
        if (STATUS_RUNNING.equals(status)) {
            // 终态写 running 会让这条记录永远像"还在跑"，而它其实已经不会再被推动了
            log.warn("拒绝把执行记录补成 running（那不是终态）: run={}", runId);
            return;
        }
        // 先建立租户再读取：否则设备线程（无租户）查不到自己刚写下的那行
        deviceTenant.runWith(deviceId, () -> runs.findById(runId).ifPresent(entity -> {
            entity.setStatus(status);
            entity.setStoppedAtIndex(stoppedAtIndex);
            entity.setStoppedAtAction(stoppedAtAction);
            entity.setError(error);
            if (stepSummaries != null) {
                entity.setStepSummaries(new LinkedHashMap<>(stepSummaries));
            }
            entity.setCompletedAt(LocalDateTime.now());
            runs.save(entity);
            log.info("执行记录已终结: run={}, status={}, stoppedAt={}, error={}",
                    runId, status, stoppedAtIndex, error);
        }));
    }

    @Override
    @Transactional(readOnly = true)
    public List<Run> recentOfDevice(String deviceId, int limit) {
        if (deviceId == null || deviceId.isBlank() || limit <= 0) {
            return List.of();
        }
        return deviceTenant.callWith(deviceId, () -> {
            List<Run> result = new ArrayList<>();
            for (BusinessRunEntity entity
                    : runs.findByDeviceIdOrderByStartedAtDesc(deviceId, PageRequest.of(0, limit))) {
                result.add(toRun(entity));
            }
            return result;
        });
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

    private static Run toRun(BusinessRunEntity entity) {
        Map<String, Object> summaries = entity.getStepSummaries() == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(entity.getStepSummaries());
        return new Run(
                entity.getId(),
                entity.getBusinessId(),
                entity.getDeploymentId(),
                entity.getBusinessVersion() == null ? 0 : entity.getBusinessVersion(),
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
}
