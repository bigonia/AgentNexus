package com.zwbd.agentnexus.sdui.orchestration.resource;

import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceBindings;
import com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan;
import com.zwbd.agentnexus.sdui.resource.device.DeviceResourceService;
import com.zwbd.agentnexus.sdui.resource.sync.ResourceSyncService;
import com.zwbd.agentnexus.sdui.v2.resource.SdInventoryReconciler;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;

@Service
@RequiredArgsConstructor
public class DeploymentMaterialPreparationService {
    private final BusinessMaterialService materials;
    private final DeviceResourceService devices;
    private final ResourceSyncService sync;
    private final SdInventoryReconciler inventory;

    private com.zwbd.agentnexus.sdui.resource.creation.StudioCreationService creations;

    @org.springframework.beans.factory.annotation.Autowired
    public void setCreations(com.zwbd.agentnexus.sdui.resource.creation.StudioCreationService service) { this.creations = service; }

    /** Prepare fixed inputs at installation time, including reconnects and installation retries. */
    public void prepareForInstall(Map<String, FrozenScenePlan> plans, DeviceBindings bindings, String deviceId) {
        if (creations != null) for (var source : plans.entrySet()) for (var planned : source.getValue().platformSteps()) {
            var step = planned.step();
            if (!com.zwbd.agentnexus.sdui.resource.creation.StudioCreationService.handles(step.action())) continue;
            var consumers = step.target() == com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole.LOCAL ? java.util.List.of(source.getKey())
                    : step.target() == com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole.TARGET ? source.getKey().equals(bindings.local())
                    ? bindings.targets() : java.util.List.of(bindings.local()) : java.util.List.<String>of();
            if (consumers.contains(deviceId)) creations.preflight(deviceId, step, false);
        }
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(45);
        var seen = new java.util.HashSet<String>();
        try {
            for (var dependency : materials.dependencies(plans, bindings)) {
                if (!dependency.deviceId().equals(deviceId) || !seen.add(dependency.input().resourceId())) continue;
                var input = dependency.input();
                try { materials.assertReady(deviceId, input); continue; }
                catch (IllegalArgumentException ignored) { /* Refresh and synchronize automatically. */ }
                var snapshot = devices.snapshot(deviceId);
                if (!snapshot.snapshotValid()) {
                    var refreshed = inventory.reconcile(deviceId).get(remaining(deadline), java.util.concurrent.TimeUnit.NANOSECONDS);
                    if (!refreshed.complete()) throw new IllegalArgumentException("设备素材清单读取失败：" + refreshed.reason());
                }
                try { materials.assertReady(deviceId, input); continue; }
                catch (IllegalArgumentException ignored) { /* The content may still need transferring. */ }
                var job = sync.ensurePresent(deviceId, input.resourceId());
                // Never install newer catalog content in place of this deployment's content.
                if (!java.util.Objects.equals(job.sha256(), input.frozen().get("sha256"))) {
                    throw new IllegalArgumentException("素材已更新，请重新部署业务");
                }
                if (java.util.List.of("failed", "paused").contains(job.state()) && !job.cleanupPending()) {
                    job = sync.retry(deviceId, job.jobId());
                }
                while (!"succeeded".equals(job.state())) {
                    if (java.util.List.of("failed", "cancelled").contains(job.state())) {
                        throw new IllegalArgumentException("素材同步失败：" + job.error());
                    }
                    java.util.concurrent.TimeUnit.NANOSECONDS.sleep(Math.min(remaining(deadline), 200_000_000L));
                    job = sync.findJob(deviceId, job.jobId()).orElseThrow(() -> new IllegalArgumentException("素材同步任务不存在"));
                }
                materials.assertReady(deviceId, input);
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalArgumentException("部署已中断，请重试部署", error);
        } catch (java.util.concurrent.TimeoutException error) {
            throw new IllegalArgumentException("素材仍在准备中，请稍后重试部署", error);
        } catch (java.util.concurrent.ExecutionException error) {
            throw new IllegalArgumentException("设备素材清单读取失败，请重试部署", error);
        }
    }

    private static long remaining(long deadline) throws java.util.concurrent.TimeoutException {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) throw new java.util.concurrent.TimeoutException();
        return remaining;
    }

}
