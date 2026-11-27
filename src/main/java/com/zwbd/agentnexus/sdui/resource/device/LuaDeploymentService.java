package com.zwbd.agentnexus.sdui.resource.device;

import com.zwbd.agentnexus.sdui.resource.catalog.CustomPageLibraryService;
import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService;
import com.zwbd.agentnexus.sdui.resource.sync.ResourceSyncService;
import com.zwbd.agentnexus.sdui.v2.resource.SdInventoryReconciler;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.system.SystemCommandService;
import com.zwbd.agentnexus.sdui.resource.device.LuaDeploymentStore.Deployment;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Durable device-level UI releases; never publishes a debug view or silently reboots a device. */
@Slf4j
@Service
@RequiredArgsConstructor
public class LuaDeploymentService {
    private final LuaDeploymentStore store;
    private final com.zwbd.agentnexus.sdui.preview.LuaPreviewPublicationService previewPublication;
    private final LuaUiService lua;
    private final DeviceResourceService devices;
    private final ResourceCatalogService catalog;
    private final CustomPageLibraryService pageLibrary;
    private final ResourceSyncService transfers;
    private final SdInventoryReconciler inventory;
    private final DeviceConnectionRegistry connections;
    private final DeviceTenantScope tenants;
    private final SystemCommandService system;
    private final org.springframework.transaction.PlatformTransactionManager transactions;
    private final java.util.concurrent.ExecutorService workers = Executors.newFixedThreadPool(2, task -> {
        var thread = new Thread(task, "device-lua-deployment"); thread.setDaemon(true); return thread;
    });
    private final Semaphore capacity = new Semaphore(2);

    public boolean online(String device) {
        devices.assertOwnedDevice(device);
        return connections.isOnline(device);
    }

    public Deployment get(String device, String deploymentId) {
        devices.assertOwnedDevice(device);
        return store.get(GlobalContext.getUserId(), device, deploymentId);
    }

    public List<Deployment> history(String device) {
        devices.assertOwnedDevice(device);
        return store.history(GlobalContext.getUserId(), device);
    }

    public List<ResourceCatalogService.ResourceView> resources(String device) {
        devices.assertOwnedDevice(device);
        var pages = pageLibrary.list();
        return catalog.list().stream().filter(r -> "lua_ui".equals(r.type())).map(r -> {
            String names = pages.stream().filter(p -> p.moduleSha256().equals(r.sha256()))
                    .map(CustomPageLibraryService.Page::name)
                    .collect(java.util.stream.Collectors.joining("、"));
            return names.isBlank() ? r : new ResourceCatalogService.ResourceView(r.id(), r.sha256(), r.type(), r.size(),
                    names, r.artist(), r.tags(), r.technicalMetadata(), r.createdAt());
        }).toList();
    }

    public Deployment deploy(String device, String requestId, String mode, String resourceId) {
        return deployChecked(device, requestId, mode, resourceId, false);
    }

    private Deployment deployChecked(String device, String requestId, String mode, String resourceId, boolean historicalRecovery) {
        devices.assertOwnedDevice(device);
        if (requestId == null || !requestId.matches("[A-Za-z0-9_-]{8,80}")) throw new IllegalArgumentException("请提供唯一部署请求标识");
        if (!List.of("resource", "native").contains(mode == null ? "" : mode)) throw new IllegalArgumentException("请选择页面模块或停用自定义页面");
        if ("resource".equals(mode) && (resourceId == null || resourceId.isBlank())) throw new IllegalArgumentException("请选择页面模块");
        var resource = "resource".equals(mode) ? catalog.find(resourceId).orElseThrow(() -> new IllegalArgumentException("页面模块不存在")).resource() : null;
        if (resource != null && !"lua_ui".equals(resource.type())) throw new IllegalArgumentException("资源必须是自定义页面模块");
        if (resource == null && resourceId != null) throw new IllegalArgumentException("停用自定义页面时不能指定模块");
        String hash = resource == null ? null : resource.sha256();
        String owner = GlobalContext.getUserId();
        var previous = store.request(owner, device, requestId);
        if (previous != null) {
            if (!Objects.equals(hash, previous.targetSha256())) throw new IllegalArgumentException("请求标识已用于其他界面配置");
            return previous;
        }
        JsonNode verification = historicalRecovery ? com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("kind", "historical_recovery")
                : resource == null ? null : previewPublication.assertDeployable(device, resource.id());
        try { return store.create(owner, device, requestId, resource == null ? null : resource.id(), hash,
                (historicalRecovery ? "历史版本恢复（非本次视觉验证）·" : "") + (resource == null ? "停用自定义页面" : resources(device).stream().filter(r -> r.id().equals(resource.id())).findFirst().orElseThrow().title()), verification); }
        catch (DataIntegrityViolationException conflict) {
            var replay = store.request(owner, device, requestId);
            if (replay != null && Objects.equals(hash, replay.targetSha256())) return replay;
            throw new IllegalStateException("设备已有未完成的界面部署，请完成部署或回退后重试");
        }
    }

    public Deployment replaceWaiting(String device, String id, String requestId, String mode, String resourceId) {
        devices.assertOwnedDevice(device);
        String owner = GlobalContext.getUserId();
        if (store.request(owner, device, requestId) != null) return deploy(device, requestId, mode, resourceId);
        return new TransactionTemplate(transactions).execute(tx -> {
            var previous = store.get(owner, device, id);
            if (!"awaiting_restart".equals(previous.state())) throw new IllegalStateException("只有等待重启的部署可以更换配置");
            store.supersedeWaiting(owner, device, id);
            var created = deploy(device, requestId, mode, resourceId);
            store.inheritPrevious(previous, created);
            return store.get(owner, device, created.id());
        });
    }

    public Deployment restart(String device, String id, boolean confirmed) {
        devices.assertOwnedDevice(device);
        if (!confirmed) throw new IllegalArgumentException("请确认重启将中断设备当前操作");
        var d = store.get(GlobalContext.getUserId(), device, id);
        if (List.of("restart_requested", "verifying", "active").contains(d.state())) return d;
        if (!connections.isOnline(device)) throw new IllegalStateException("设备离线，上线后再应用配置");
        store.restart(GlobalContext.getUserId(), device, id);
        return store.get(GlobalContext.getUserId(), device, id);
    }

    /** Rollback is another explicit release, and requires its own restart confirmation. */
    public Deployment rollback(String device, String id, String requestId) {
        devices.assertOwnedDevice(device);
        String owner = GlobalContext.getUserId();
        var d = store.get(owner, device, id);
        if (!List.of("resource", "native").contains(Objects.toString(d.previousMode(), "")))
            throw new IllegalStateException("没有可恢复的发布前配置，可显式部署原生界面");
        if (("native".equals(d.previousMode()) && d.targetSha256() == null)
                || ("resource".equals(d.previousMode()) && Objects.equals(d.previousSha256(), d.targetSha256())))
            throw new IllegalStateException("部署前配置与当前目标相同，无需回退");
        String resource = "resource".equals(d.previousMode()) ? resources(device).stream()
                .filter(r -> r.sha256().equals(d.previousSha256())).map(ResourceCatalogService.ResourceView::id)
                .findFirst().orElseThrow(() -> new IllegalStateException("上一版本源码已不在资源库，请重新上传")) : null;
        return new TransactionTemplate(transactions).execute(tx -> {
            // Serialize API-side replacement with background device work through the same lease guard.
            store.supersedeWaiting(owner, device, id);
            return deployChecked(device, requestId, d.previousMode(), resource, true);
        });
    }

    @Scheduled(fixedDelay = 2000)
    public void progress() {
        while (capacity.tryAcquire()) {
            Deployment d;
            try { d = store.claim(); }
            catch (RuntimeException e) { capacity.release(); log.warn("Lua 部署任务领取失败: {}", e.getMessage()); return; }
            if (d == null) { capacity.release(); return; }
            try {
                workers.execute(() -> {
                    try {
                        if (!d.userId().equals(tenants.ownerOf(d.deviceId()))) {
                            store.transition(d, "failed", "设备归属已变化，部署已停止", 0); return;
                        }
                        tenants.runWith(d.deviceId(), () -> advance(d));
                    } catch (RuntimeException e) {
                        log.warn("Lua 部署失败: device={}, deployment={}, state={}, reason={}", d.deviceId(), d.id(), d.state(), e.getMessage());
                        store.transition(d, "failed", Objects.toString(e.getMessage(), "界面部署失败"), 0);
                    } finally { store.release(d); capacity.release(); }
                });
            } catch (java.util.concurrent.RejectedExecutionException e) { store.release(d); capacity.release(); return; }
        }
    }

    void advance(Deployment d) {
        boolean timed = !List.of("active", "awaiting_restart").contains(d.state());
        if (timed && d.deadline() != null && d.deadline().isBefore(Instant.now())) {
            store.transition(d, "failed", "部署等待超时；配置可能已保存，请核对设备状态后重试或回退", 0); return;
        }
        if (!connections.isOnline(d.deviceId())) { store.transition(d, d.state(), "设备离线，等待重新上线", 15); return; }
        switch (d.state()) {
            case "preparing" -> {
                var actual = observe(d, true);
                if (!actual.confirmed()) {
                    if ("unsupported".equals(actual.error())) throw new IllegalStateException("设备尚未支持 Lua 界面部署协议");
                    store.transition(d, "preparing", actual.error(), 10); return;
                }
                if (d.targetSha256() != null) previewPublication.assertObserved(store.verification(d), actual.state(), d.targetSha256());
                if (matches(d.targetSha256(), actual)) { store.transition(d, "active", null, 30); return; }
                if (d.targetSha256() == null) { store.transition(d, "selecting", null, 0); return; }
                if (actual.storage() == null || !"ready".equals(actual.storage().path("state").asText()))
                    throw new IllegalStateException("SD 存储不可用，无法部署 Lua 资源");
                var transfer = transfers.ensurePresent(d.deviceId(), d.resourceId());
                store.transfer(d, transfer.jobId());
                store.transition(d, "importing", null, 2);
            }
            case "importing" -> {
                var transfer = transfers.findJob(d.deviceId(), d.transferJobId())
                        .orElseThrow(() -> new IllegalStateException("资源导入记录不存在，请重新部署"));
                if (List.of("failed", "cancelled").contains(transfer.state())) throw new IllegalStateException("Lua 资源导入失败：" + transfer.error());
                store.transition(d, "succeeded".equals(transfer.state()) ? "selecting" : "importing", null, 2);
            }
            case "selecting" -> {
                var actual = observe(d, false);
                if (!actual.confirmed()) { store.transition(d, "selecting", actual.error(), 10); return; }
                if (d.targetSha256() != null) previewPublication.assertObserved(store.verification(d), actual.state(), d.targetSha256());
                if (matches(d.targetSha256(), actual)) { store.transition(d, "active", null, 30); return; }
                if (!configured(d.targetSha256(), actual.state())) {
                    if (d.targetSha256() != null) {
                        var snapshot = devices.snapshot(d.deviceId());
                        if (!snapshot.snapshotValid() || snapshot.items().stream().noneMatch(item -> d.targetSha256().equals(item.sha256())
                                && item.recognized() && !item.metadataMismatch())) {
                            var refreshed = inventory.reconcile(d.deviceId()).join();
                            if (!refreshed.complete()) throw new IllegalStateException("资源清单确认失败：" + refreshed.reason());
                        }
                    }
                    if (!store.ownsLease(d)) return;
                    var selected = d.targetSha256() == null ? lua.disable(d.deviceId()) : lua.select(d.deviceId(), d.targetSha256());
                    store.command(d, selected);
                    if (!selected.confirmed()) {
                        if (selected.error() != null && !List.of("timeout", "not_connected").contains(selected.error()))
                            throw new IllegalStateException("Lua 配置被终端拒绝：" + selected.error());
                        // Selection may have committed before a connection failure; reconcile before doing anything else.
                        store.transition(d, "verifying", selected.error(), 3); store.verificationDeadline(d); return;
                    }
                }
                store.transition(d, "awaiting_restart", null, 15);
            }
            case "restart_requested" -> {
                // Persist BEFORE sending. A process crash cannot cause an automatic second reboot.
                if (!store.transition(d, "verifying", null, 5)) return;
                store.verificationDeadline(d);
                var result = system.reboot(d.deviceId()).orTimeout(12, TimeUnit.SECONDS).join();
                store.command(d, result);
                if (!result.ok() && !List.of("timeout", "not_connected").contains(Objects.toString(result.error(), "")))
                    throw new IllegalStateException("重启被拒绝：" + result.error());
            }
            case "awaiting_restart", "verifying", "active" -> {
                var actual = observe(d, false);
                if (!actual.confirmed()) { store.transition(d, d.state(), actual.error(), 15); return; }
                if (!configured(d.targetSha256(), actual.state())) {
                    store.transition(d, "active".equals(d.state()) ? "drifted" : "failed",
                            d.error() == null ? "设备配置与部署目标不一致，请重新部署或回退" : d.error() + "；设备配置未切换到目标版本", 0); return;
                }
                if (matches(d.targetSha256(), actual)) { store.transition(d, "active", null, 30); return; }
                if (actual.state().path("restart_required").asBoolean(false)) {
                    store.transition(d, "awaiting_restart", null, 15); return;
                }
                if ("failed".equals(actual.state().path("state").asText())) {
                    store.transition(d, "runtime_failed", "自定义页面模块加载或运行失败，请更新模块或停用；业务配置已保留", 0); return;
                }
                store.transition(d, d.state(), "等待终端完成启动加载", 10);
            }
            default -> { }
        }
    }

    private LuaUiService.Receipt observe(Deployment d, boolean capturePrevious) {
        var actual = lua.status(d.deviceId());
        store.observed(d, actual, capturePrevious && actual.confirmed());
        return actual;
    }

    static boolean configured(String target, JsonNode state) {
        if (state == null) return false;
        return target == null ? "native".equals(state.path("configured").asText())
                : "resource".equals(state.path("configured").asText()) && target.equals(state.path("configured_sha256").asText());
    }

    static boolean matches(String target, LuaUiService.Receipt actual) {
        if (!actual.confirmed() || !configured(target, actual.state())) return false;
        if (target != null) return actual.configuredResourceLoaded();
        var state = actual.state();
        return state.path("api_version").asInt(-1) == 2 && state.path("boot_complete").isBoolean()
                && state.path("boot_complete").asBoolean() && state.path("restart_required").isBoolean()
                && !state.path("restart_required").asBoolean() && "native".equals(state.path("state").asText());
    }

    @PreDestroy public void close() { workers.shutdownNow(); }
}
