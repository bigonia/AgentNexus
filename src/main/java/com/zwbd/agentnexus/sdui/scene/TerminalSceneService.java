package com.zwbd.agentnexus.sdui.scene;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.v2.session.DeviceRuntimeReadyEvent;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

import static com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry.*;

/** All scene transitions and input consumption run on the existing tenant-aware device lane. */
@Service
@RequiredArgsConstructor
@Slf4j
public class TerminalSceneService {
    private com.zwbd.agentnexus.sdui.workflow.WorkflowInteractionRuntime interactions;

    public void setInteractions(@org.springframework.context.annotation.Lazy com.zwbd.agentnexus.sdui.workflow.WorkflowInteractionRuntime interactions) {
        this.interactions = interactions;
    }
    private com.zwbd.agentnexus.sdui.app.installation.AppTerminalService apps;
    @org.springframework.beans.factory.annotation.Autowired
    public void setApps(@org.springframework.context.annotation.Lazy com.zwbd.agentnexus.sdui.app.installation.AppTerminalService apps) { this.apps = apps; }

    public record Scene(String id, String type, String name) { }
    public record Configure(boolean enabled, String navigationTrigger,
                            List<String> order) {
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void unknown(String key, Object value) { throw new IllegalArgumentException("未知参数：" + key); }
    }
    public record Status(boolean enabled, String navigationTrigger,
                         List<String> order, List<Scene> scenes, String primaryScene, String currentScene,
                         String entryMode, boolean confirmed, String error,
                         List<String> navigationTriggers, String resource) { }

    public static class SceneFailure extends RuntimeException {
        public final String code;
        public SceneFailure(String code, String reason) {
            super(reason == null ? "场景操作失败" : reason);
            this.code = code == null ? "operation_failed" : code;
        }
    }

    private com.zwbd.agentnexus.sdui.v2.display.LocalPageService localPages;
    @org.springframework.beans.factory.annotation.Autowired
    public void setLocalPages(com.zwbd.agentnexus.sdui.v2.display.LocalPageService pages) { this.localPages = pages; }
    private final TerminalSceneStore store;
    private final TerminalSceneRegistry registry;
    private final BusinessConfigService configs;
    private final BusinessDeploymentStore deployments;
    private final CapabilityQueryService capabilities;
    private final PrimaryViewPublisher views;
    private final DeviceTaskExecutor tasks;
    private final DeviceTenantScope tenant;
    private final FlowRuntimePorts.DeviceWork generations;
    private final AudioStreamService audio;
    private final JdbcTemplate jdbc;
    private final com.zwbd.agentnexus.security.AgentTokenService userTokens;
    private com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentRuntimePort deploymentRuntime;

    public void setDeploymentRuntime(com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentRuntimePort runtime) {
        this.deploymentRuntime = runtime;
    }

    private com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDefinitionStore definitions;

    public void setDefinitions(com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDefinitionStore definitions) {
        this.definitions = definitions;
    }

    private void owns(String deviceId) {
        if (capabilities.device(deviceId).isEmpty()) throw new SceneFailure("device_not_found", "设备不存在或不属于当前账号");
    }

    public static String clientId() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getDetails() instanceof String id && (id.startsWith("agent:") || id.startsWith("app:"))
                ? id : "login:" + GlobalContext.getUserId();
    }

    public long viewRevision(String deviceId) { return registry.viewRevision(deviceId); }

    public Status status(String deviceId) {
        owns(deviceId);
        return statusInternal(deviceId);
    }

    private List<Scene> scenes(String deviceId, TerminalSceneStore.Settings settings) {
        return apps == null ? List.of() : apps.scenes(deviceId);
    }

    private List<String> order(String deviceId, TerminalSceneStore.Settings settings) {
        List<String> available = scenes(deviceId, settings).stream().map(Scene::id).toList();
        List<String> result = new ArrayList<>(settings.order().stream().filter(available::contains).distinct().toList());
        available.stream().filter(id -> !result.contains(id)).forEach(result::add);
        return result;
    }

    private Status statusInternal(String deviceId) {
        var settings = store.settings(deviceId);
        var foreground = registry.foreground(deviceId);
        List<String> order = order(deviceId, settings);
        return new Status(settings.enabled(), null,
                order, scenes(deviceId, settings), primaryScene(deviceId),
                foreground == null ? null : foreground.scene, foreground == null ? null : foreground.mode,
                foreground != null && foreground.confirmed, foreground == null ? null : foreground.error,
                registry.navigationTriggers(deviceId), resource(deviceId));
    }

    public Status configure(String deviceId, Configure request) {
        owns(deviceId);
        if (request.navigationTrigger() != null) throw new IllegalArgumentException("导航固定为双击 A，不能由业务配置");
        return lane(deviceId, () -> {
            requireOnline(deviceId);
            requireIdle(deviceId);
            var previous = store.settings(deviceId);
            var candidate = new TerminalSceneStore.Settings(request.enabled(), null,
                    request.order(), previous.navigationToken() == null ? token() : previous.navigationToken());
            Set<String> available = new HashSet<>(scenes(deviceId, candidate).stream().map(Scene::id).toList());

            if (candidate.enabled() && available.size() > 5) throw new IllegalArgumentException("场景主页最多支持 5 个场景");
            for (Scene scene : scenes(deviceId, candidate)) {
                if (candidate.enabled() && (scene.name().isBlank() || bytes(scene.name()) > 48))
                    throw new IllegalArgumentException("场景名称须符合菜单 1～48 UTF-8 字节限制");
            }
            if (request.order() == null || request.order().size() != new HashSet<>(request.order()).size()
                    || !available.equals(new HashSet<>(request.order()))) throw new IllegalArgumentException("顺序须包含全部场景且不重复");
            applySettings(deviceId, previous, candidate);
            if (candidate.enabled()) {
                restorePrimary(deviceId);
            } else {
                abandon(deviceId, "cancelled");
                registry.foreground(deviceId, null);
                temporaryPages.remove(deviceId);
                String business = request.order().isEmpty() ? null : request.order().get(0);
                if (business != null && apps != null) apps.restore(deviceId, business);
                else require(views.deliver(deviceId, com.zwbd.agentnexus.sdui.v2.display.V2SystemViews.deviceDefault(), null));
            }
            return statusInternal(deviceId);
        });
    }

    public String configuredPrimary(String deviceId) {
        return registry.enabled(deviceId) ? primaryScene(deviceId) : null;
    }

    private String primaryScene(String deviceId) {
        String home = apps == null ? null : apps.home(deviceId);
        return home == null ? HOME : home;
    }

    private void requireActiveClient(String client) {
        if (client.startsWith("agent:") && !userTokens.isActive(client.substring(6), GlobalContext.getUserId()))
            throw new SceneFailure("credential_revoked", "用户或 Token 已失效，未继续执行");
    }

    /** Account-authorized callers share the device session and execute on its command lane. */
    public <T> T presentation(String deviceId, Supplier<T> action) {
        return presentation(deviceId, false, action);
    }

    /** Independent light commands do not install display rules or create a display session. */
    public <T> T lightPresentation(String deviceId, Supplier<T> action) {
        return presentation(deviceId, action);
    }

    /** Shared playback control executes on the same device command lane. */
    public <T> T playbackPresentation(String deviceId, Supplier<T> action) {
        return presentation(deviceId, true, action);
    }

    private <T> T presentation(String deviceId, boolean playbackControl, Supplier<T> action) {
        owns(deviceId);
        String client = clientId();
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return lane(deviceId, () -> {
            requireActiveClient(client);
            requireOnline(deviceId);
            var previous = SecurityContextHolder.getContext();
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(authentication);
            SecurityContextHolder.setContext(context);
            try { return action.get(); }
            finally { SecurityContextHolder.setContext(previous); }
        });
    }

    /** Called inside presentation's device lane, after a confirmed display update. */
    public void presentationLifetime(String deviceId, int seconds, PrimaryViewPublisher.SavedView ignored) {
        if (Boolean.TRUE.equals(businessDisplay.get())) return;
        var temporary = temporaryPages.get(deviceId);
        if (temporary != null) temporary.deadline = System.currentTimeMillis() + (seconds > 0 ? seconds : 10) * 1000L;
    }

    private static final class TemporaryPage {
        final PrimaryViewPublisher.SavedView view;
        final String rule;
        final Foreground foreground;
        volatile long deadline;
        volatile long viewRevision;
        volatile Map<String, Object> expected;
        TemporaryPage(PrimaryViewPublisher.SavedView view, String rule, Foreground foreground) {
            this.view = view; this.rule = rule; this.foreground = foreground;
        }
    }
    private final ThreadLocal<Boolean> businessDisplay = new ThreadLocal<>();

    public <T> T businessPresentation(String deviceId, Supplier<T> action) {
        return presentation(deviceId, () -> {
            Boolean previous = businessDisplay.get();
            businessDisplay.set(true);
            try { return action.get(); }
            finally { if (previous == null) businessDisplay.remove(); else businessDisplay.set(previous); }
        });
    }

    private final Map<String, TemporaryPage> temporaryPages = new ConcurrentHashMap<>();

    /** A persistent application owns its page until explicit navigation. */
    public void retainPresentation(String deviceId) {
        presentation(deviceId, () -> { temporaryPages.remove(deviceId); return true; });
    }

    public void beginTemporary(String deviceId) {
        // Temporary displays over home are restored to the default page, never to a stale status page.
        temporaryPages.computeIfAbsent(deviceId, key -> new TemporaryPage(
                views.capture(key), views.currentSceneId(key).orElse(null), registry.foreground(key)));
    }

    public void finishTemporary(String deviceId, boolean accepted, int seconds) {
        var page = temporaryPages.get(deviceId);
        if (page == null) return;
        if (!accepted && page.deadline == 0) temporaryPages.remove(deviceId, page);
        else if (accepted) {
            page.deadline = System.currentTimeMillis() + Math.max(1, seconds) * 1000L;
            page.viewRevision = registry.viewRevision(deviceId);
            page.expected = null;
            if (localPages != null) localPages.query(deviceId).thenAccept(outcome -> {
                if (!outcome.ok() || temporaryPages.get(deviceId) != page) return;
                var front = localPages.front(deviceId).orElse(null);
                if (front != null && !front.local()) page.expected = new java.util.concurrent.ConcurrentHashMap<>(front.expected());
                else temporaryPages.remove(deviceId, page);
            });
        }
    }

    /** Playback queries/stops must remain possible while audio is busy. */
    public <T> T presentationControl(String deviceId, Supplier<T> action) {
        return presentation(deviceId, action);
    }

    /** Clear the shared device presentation. */
    public Status clearPresentation(String deviceId) {
        return presentation(deviceId, () -> {
            temporaryPages.remove(deviceId);
            show(deviceId, HOME, "navigation", null);
            return statusInternal(deviceId);
        });
    }

    public com.zwbd.agentnexus.sdui.agent.AgentOperationService.AgentResult deviceOperation(
            String deviceId, boolean temporaryDisplay,
            Supplier<com.zwbd.agentnexus.sdui.agent.AgentOperationService.AgentResult> operation) {
        requireOnline(deviceId);
        boolean display = temporaryDisplay && !Boolean.TRUE.equals(businessDisplay.get());
        if (display) beginTemporary(deviceId);
        try {
            var result = operation.get();
            if (display) finishTemporary(deviceId, result.ok(), 10);
            return result;
        } catch (RuntimeException error) {
            if (display) finishTemporary(deviceId, false, 10);
            throw error;
        }
    }

    /** Restore the configured home, including its deployed initialization flow. */
    public boolean restorePrimary(String deviceId) {
        return restorePrimary(deviceId, "navigation");
    }

    private boolean restorePrimary(String deviceId, String reason) {
        if (!registry.enabled(deviceId)) return false;
        temporaryPages.remove(deviceId);
        show(deviceId, HOME, reason, null);
        return true;
    }

    public void prepareDebugView(String deviceId) {
        owns(deviceId);
        beginTemporary(deviceId);
    }

    public void debugUiAccepted(String deviceId) {
        finishTemporary(deviceId, true, 10);
    }

    public Status enter(String deviceId, String scene, boolean agentCaller) {
        owns(deviceId);
        if (scene == null || !Set.of(HOME, "apps").contains(scene) && !order(deviceId, store.settings(deviceId)).contains(scene))
            throw new SceneFailure("scene_not_found", "场景不存在");

        String client = null;
        return lane(deviceId, () -> {
            requireManaged(deviceId);
            requireIdle(deviceId);
            var current = registry.foreground(deviceId);
            show(deviceId, scene, "manual", client);

            return statusInternal(deviceId);
        });
    }

    /** Called before deployment-token resolution, on the existing device execution lane. */
    public boolean handleReport(String deviceId, String reported) {
        var settings = store.settings(deviceId);
        if (!settings.enabled()) return false;
        var current = registry.foreground(deviceId);
        if (reported.startsWith("nexus.back.")) {
            String identity = reported.substring("nexus.back.".length());
            int separator = identity.lastIndexOf('.');
            if (separator < 0) return true;
            var outcome = views.returnPage(deviceId, identity.substring(0, separator), identity.substring(separator + 1));
            if (outcome.ok()) {
                temporaryPages.remove(deviceId);
                generations.advanceGeneration(deviceId);
            } else log.info("页面返回未执行: device={}, error={}", deviceId, outcome.error());
            return true;
        }
        if ("nexus.apps".equals(reported)) {
            requireIdle(deviceId);
            show(deviceId, "apps", "manual", null);
            return true;
        }
        if (current == null || !current.confirmed) return reported.startsWith("ns_");
        return reported.startsWith("ns_"); // Stale platform-generated tokens never enter business routing.
    }

    private void abandon(String deviceId, String state) {
        temporaryPages.remove(deviceId);
    }

    private void show(String deviceId, String target, String mode, String client) {
        temporaryPages.remove(deviceId);
        if (target == null || HOME.equals(target)) target = primaryScene(deviceId);
        Foreground next = new Foreground(); next.scene = target; next.mode = mode;
        if ("apps".equals(target)) {
            if (apps == null) throw new SceneFailure("apps_unavailable", "统一应用服务未就绪");
            apps.showApps(deviceId, 0);
            views.forgetNavigation(deviceId);
            next.confirmed = true;
        } else if (HOME.equals(target)) {
            next.section = new LinkedHashMap<>(section("text_section", Map.of("title", "AgentNexus", "text", "Start\n与 Agent 对话开始\n双击 A 选择应用")));
            next.section.put("pageId", "home");
            publish(deviceId, next, HOME_RULE);
        } else {
            if (apps == null || !apps.bound(deviceId, target)) throw new SceneFailure("scene_not_found", "统一安装不存在或未启用");
            if ("manual".equals(mode)) apps.openForDevice(deviceId, target);
            else apps.restore(deviceId, target);
            next.confirmed = true;
        }
        abandon(deviceId, "cancelled");
        registry.foreground(deviceId, next);
        generations.advanceGeneration(deviceId);
    }

    private void publish(String deviceId, Foreground foreground, String rule) {
        registry.switching(deviceId, () -> { require(views.deliver(deviceId, foreground.section, rule)); return null; });
        foreground.confirmed = true;
        foreground.ruleId = rule;
        foreground.error = null;
    }

    private boolean displayable(String deviceId, String id) { return apps != null && apps.bound(deviceId, id); }

    private void applySettings(String deviceId, TerminalSceneStore.Settings previous, TerminalSceneStore.Settings candidate) {
        registry.candidate(deviceId, candidate, () -> { require(configs.refreshProjection(deviceId).join()); return null; });
        try {
            store.save(deviceId, GlobalContext.getUserId(), candidate);
        } catch (RuntimeException failure) {
            try { registry.candidate(deviceId, previous, () -> { require(configs.refreshProjection(deviceId).join()); return null; }); }
            catch (RuntimeException rollback) { failure.addSuppressed(rollback); }
            throw failure;
        }
    }

    private void requireManaged(String deviceId) {
        requireOnline(deviceId);
        if (!registry.enabled(deviceId)) throw new SceneFailure("scene_not_enabled", "请先启用首页管理");
    }

    private void requireOnline(String deviceId) {
        if (!capabilities.online(deviceId)) throw new SceneFailure("device_offline", "设备离线");
    }

    private String resource(String deviceId) {
        return audio.directionOf(deviceId) == AudioStreamService.Direction.UPLINK ? "recording" : "idle";
    }
    private void requireIdle(String deviceId) {
        if (audio.directionOf(deviceId) == AudioStreamService.Direction.UPLINK)
            throw new SceneFailure("audio_busy", "设备正在录音，请先正常结束录音");
    }

    private <T> T lane(String deviceId, Supplier<T> action) {
        long deadline = System.currentTimeMillis() + 30_000;
        String owner = GlobalContext.getUserId();
        Map<String, Object> expected = localPages == null ? null : localPages.currentExpected(deviceId);
        try {
            return tasks.submit(deviceId, "scene.operation", () -> tenant.callWith(deviceId, () -> {
                if (System.currentTimeMillis() >= deadline) throw new SceneFailure("timeout", "场景操作排队超时");
                if (!owner.equals(GlobalContext.getUserId())) throw new SceneFailure("device_not_found", "设备归属已变化");
                return localPages == null ? action.get() : localPages.withExpected(deviceId, expected, action);
            })).get(90, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); throw new SceneFailure("interrupted", "请求已中断");
        } catch (TimeoutException e) { throw new SceneFailure("timeout", "场景操作超时，请刷新状态"); }
        catch (ExecutionException e) {
            if (e.getCause() instanceof RejectedExecutionException) throw new SceneFailure("queue_full", "设备任务队列已满，请稍后重试");
            if (e.getCause() instanceof RuntimeException failure) throw failure;
            throw new IllegalStateException("场景操作失败", e.getCause());
        }
    }

    @EventListener
    @org.springframework.core.annotation.Order(0)
    public void ready(DeviceRuntimeReadyEvent event) {
        String deviceId = event.deviceId();
        registry.foreground(deviceId, null);
        views.forgetNavigation(deviceId);
        temporaryPages.remove(deviceId);
        try {
            var previous = store.settings(deviceId);
            if (previous.navigationToken() == null || !previous.enabled()) {
                var initial = new TerminalSceneStore.Settings(true, null,
                        previous.order(), previous.navigationToken() == null ? token() : previous.navigationToken());
                applySettings(deviceId, previous, initial);
            } else require(configs.refreshProjection(deviceId).join());
            restorePrimary(deviceId, "device_ready");
        } catch (RuntimeException e) {
            Foreground failed = new Foreground(); failed.error = e.getMessage();
            registry.foreground(deviceId, failed);
            log.warn("场景恢复失败: device={}", deviceId, e);
        }
    }

    @EventListener
    public void projectionApplied(TerminalProjectionAppliedEvent event) {
        tasks.execute(event.deviceId(), "page.projection", () -> tenant.runWith(event.deviceId(), () -> {
            if (temporaryPages.containsKey(event.deviceId())) return;
            // Installing the application launcher also refreshes the projection. Its queued
            // notification must not replace the launcher with the business selection page.
            var current = registry.foreground(event.deviceId());
            if (current == null) restorePrimary(event.deviceId(), "projection_applied");
        }));
    }

    @EventListener
    public void disconnected(com.zwbd.agentnexus.sdui.v2.session.DeviceDisconnectedEvent event) {
        tasks.execute(event.deviceId(), "scene.disconnected", () -> tenant.runWith(event.deviceId(), () -> {
            views.forgetNavigation(event.deviceId());
            registry.foreground(event.deviceId(), null);
            temporaryPages.remove(event.deviceId());
        }));
    }

    @EventListener
    public void cleared(com.zwbd.agentnexus.sdui.v2.business.BusinessClearedEvent event) {
        if (event.reason() == com.zwbd.agentnexus.sdui.v2.business.BusinessClearedEvent.Reason.DEVICE_FORGOTTEN) {
            views.forgetNavigation(event.deviceId());
            store.forget(event.deviceId());
            registry.forget(event.deviceId());
            return;
        }
        if (event.reason() != com.zwbd.agentnexus.sdui.v2.business.BusinessClearedEvent.Reason.RESET_REQUESTED) return;
        tasks.execute(event.deviceId(), "scene.reset.restore", () -> tenant.runWith(event.deviceId(), () -> {
            if (!registry.enabled(event.deviceId())) return;
            abandon(event.deviceId(), "interrupted");
            views.forgetNavigation(event.deviceId());
            require(configs.refreshProjection(event.deviceId()).join());
            restorePrimary(event.deviceId(), "business_reset");
        }));
    }

    @Scheduled(fixedDelay = 1000)
    public void expire() {
        temporaryPages.forEach((device, page) -> {
            if (page.deadline <= 0 || page.deadline > System.currentTimeMillis()) return;
            tasks.execute(device, "page.restore", () -> tenant.runWith(device, () -> {
                if (temporaryPages.get(device) != page || page.deadline > System.currentTimeMillis()) return;
                if (registry.viewRevision(device) != page.viewRevision) { temporaryPages.remove(device, page); return; }
                if (localPages != null && page.expected == null) { temporaryPages.remove(device, page); return; }
                try {
                    java.util.function.Supplier<Boolean> restore = () -> {
                        boolean saved = page.view != null && (page.view.section() != null || page.view.image() != null
                                || page.view.canvas() != null || page.view.resourceImage() != null);
                        boolean overHome = page.foreground == null || HOME.equals(page.foreground.scene) || HOME_RULE.equals(page.rule);
                        if (!overHome && saved && (page.rule == null || displayable(device, page.foreground.scene)
                                || configs.effectiveDeviceState(device).stream().anyMatch(state -> state.config().scenes().stream().anyMatch(scene -> Objects.equals(scene.id(), page.rule))))) {
                            require(views.restore(device, page.rule, page.view).join());
                            registry.foreground(device, page.foreground);
                            temporaryPages.remove(device, page);
                        } else restorePrimary(device, "temporary_page_expired");
                        return true;
                    };
                    if (localPages != null) localPages.withExpected(device, page.expected, restore); else restore.get();
                } catch (RuntimeException error) {
                    log.warn("临时页面恢复未确认: device={}, error={}", device, error.getMessage());
                }
            }));
        });
    }

    private static Map<String, Object> section(String type, Map<String, Object> fields) {
        return Map.of("sectionId", "nexus-" + UUID.randomUUID().toString().substring(0, 8), "sectionType", type, "fields", fields);
    }
    private static String token() { return "ns_" + UUID.randomUUID().toString().replace("-", ""); }
    private static int bytes(String text) { return text.getBytes(StandardCharsets.UTF_8).length; }
    private static void require(com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService.Outcome result) {
        if (!result.ok()) throw new SceneFailure(result.error(), "终端未接受操作：" + result.error());
    }
}
