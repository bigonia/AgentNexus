package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialService;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService;
import com.zwbd.agentnexus.sdui.resource.sync.ResourceSyncService;
import com.zwbd.agentnexus.sdui.v2.resource.SdInventoryReconciler;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.Set;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Shared preparation, always before entering a presentation device lane. */
@Service
@RequiredArgsConstructor
public class AgentMaterialPreparationService {
    private final ResourceCatalogService materials;
    private final BusinessMaterialService readiness;
    private final ResourceSyncService sync;
    private final SdInventoryReconciler inventory;
    private final AgentDeviceService devices;

    public void prepare(String device, String resourceId, Runnable checkpoint) {
        check(device, checkpoint);
        var resource = materials.find(resourceId).orElseThrow(() -> new IllegalArgumentException("素材不存在")).resource();
        var fixed = readiness.resolve(new ValueArgument.Catalog(resourceId, null, Map.of()), resource.type(), false);
        check(device, checkpoint);
        try { readiness.assertReady(device, fixed); return; }
        catch (IllegalArgumentException ignored) { }
        try {
            var refresh = inventory.reconcile(device).get(30, TimeUnit.SECONDS);
            check(device, checkpoint);
            if (!refresh.complete()) throw new IllegalStateException("素材清单核对失败：" + refresh.reason());
            try { readiness.assertReady(device, fixed); return; }
            catch (IllegalArgumentException ignored) { }
            check(device, checkpoint);
            var job = sync.ensurePresent(device, resourceId);
            long deadline = System.currentTimeMillis() + 5 * 60_000;
            while (true) {
                check(device, checkpoint);
                var current = sync.findJob(device, job.jobId()).orElseThrow(() -> new IllegalStateException("素材准备任务不存在"));
                if ("succeeded".equals(current.state())) break;
                if (Set.of("failed", "cancelled", "paused").contains(current.state()))
                    throw new IllegalStateException("素材准备未完成：" + current.state() + (current.error() == null ? "" : " / " + current.error()));
                if (System.currentTimeMillis() >= deadline) throw new IllegalStateException("素材准备等待超时，设备同步可能仍在继续；请查询后重试");
                TimeUnit.MILLISECONDS.sleep(250);
            }
            check(device, checkpoint);
            var reconciled = inventory.reconcile(device).get(30, TimeUnit.SECONDS);
            if (!reconciled.complete()) throw new IllegalStateException("素材已传输，但可用状态尚未确认：" + reconciled.reason());
            check(device, checkpoint);
            readiness.assertReady(device, fixed);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("素材准备等待中断，未继续消费");
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("素材准备状态未确认，未继续消费");
        }
    }

    private void check(String device, Runnable checkpoint) {
        checkpoint.run();
        if (!devices.ownsDevice(device)) throw new IllegalArgumentException("设备已释放或转交");
    }
}
