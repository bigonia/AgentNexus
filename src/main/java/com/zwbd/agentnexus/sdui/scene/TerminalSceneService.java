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

    @org.springframework.beans.factory.annotation.Autowired
    public void setInteractions(@org.springframework.context.annotation.Lazy com.zwbd.agentnexus.sdui.workflow.WorkflowInteractionRuntime interactions) {
        this.interactions = interactions;
    }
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

    @org.springframework.beans.factory.annotation.Autowired
    public void setDeploymentRuntime(com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentRuntimePort runtime) {
        this.deploymentRuntime = runtime;
    }

    private com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDefinitionStore definitions;

    @org.springframework.beans.factory.annotation.Autowired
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

    public Status status(String deviceId) {
        owns(deviceId);
        return statusInternal(deviceId);
    }

    private List<Scene> scenes(String deviceId, TerminalSceneStore.Settings settings) {
        List<Scene> available = new ArrayList<>();
        var applied = deployments.activeAppliedOfDevice(deviceId).stream().sorted((left, right) ->
                com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceDeploymentSelection.compareInstallOrder(right, left, deviceId)).toList();
        for (var deployment : applied) {
            Object rawName = deployment.businessSnapshot().get("name");
            String name = rawName instanceof String value && !value.isBlank() ? value : definitions == null ? "未命名业务"
                    : definitions.find(deployment.businessId()).map(stored -> stored.definition().name())
                        .filter(value -> value != null && !value.isBlank()).orElse("未命名业务");
            available.add(new Scene(deployment.id(), "business", name));
        }

        return available;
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
        return new Status(settings.enabled(), settings.navigationTrigger(),
                order, scenes(deviceId, settings), configuredPage(deviceId, settings),
                foreground == null ? null : foreground.scene, foreground == null ? null : foreground.mode,
                foreground != null && foreground.confirmed, foreground == null ? null : foreground.error,
                registry.navigationTriggers(deviceId), resource(deviceId));
    }

    public Status configure(String deviceId, Configure request) {
        owns(deviceId);
        return lane(deviceId, () -> {
            requireOnline(deviceId);
            requireIdle(deviceId);
            var previous = store.settings(deviceId);
            var candidate = new TerminalSceneStore.Settings(request.enabled(), request.navigationTrigger(),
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
                if (business != null && deploymentRuntime != null) deployments.find(business)
                        .ifPresent(deployment -> deploymentRuntime.executeInitialization(deployment, deviceId));
                else require(views.deliver(deviceId, com.zwbd.agentnexus.sdui.v2.display.V2SystemViews.deviceDefault(), null));
            }
            return statusInternal(deviceId);
        });
    }

    public String configuredPrimary(String deviceId) {
        return registry.enabled(deviceId) ? primaryTarget(deviceId) : null;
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

    /** Return to the business selection page without replaying a business initialization. */
    public boolean restorePrimary(String deviceId) {
        return restorePrimary(deviceId, "navigation");
    }

    private boolean restorePrimary(String deviceId, String reason) {
        if (!registry.enabled(deviceId)) return false;
        temporaryPages.remove(deviceId);
        show(deviceId, HOME, reason, null);
        return true;
    }

    private String primaryTarget(String deviceId) {
        var settings = store.settings(deviceId);
        if (configuredPage(deviceId, settings) == null) return HOME;
        return order(deviceId, settings).stream()
                .filter(id -> displayable(deviceId, id))
                .findFirst().orElse(HOME);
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
        if (scene == null || !HOME.equals(scene) && !order(deviceId, store.settings(deviceId)).contains(scene))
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
        if (Objects.equals(settings.navigationToken(), reported)) {
            if (interactions != null && interactions.navigate(deviceId)) return true;
            if (current == null || !current.confirmed) return true;
            try { requireIdle(deviceId); show(deviceId, HOME, "manual", null); }
            catch (SceneFailure e) { current.error = e.getMessage(); log.info("导航未执行: device={}, reason={}", deviceId, e.code); }
            return true;
        }
        if (current == null || !current.confirmed) return reported.startsWith("ns_");
        if (current.routes.containsKey(reported)) {
            try {
                requireIdle(deviceId);
                String target = current.routes.get(reported);
                selectPrimary(deviceId, target);
            }
            catch (RuntimeException e) {
                var failed = registry.foreground(deviceId);
                if (failed != null) failed.error = e.getMessage();
                log.warn("主页面选择失败: device={}, error={}", deviceId, e.getMessage());
            }
            return true;
        }
        return reported.startsWith("ns_"); // Stale platform-generated tokens never enter business routing.
    }

    private void abandon(String deviceId, String state) {
        temporaryPages.remove(deviceId);
    }

    private void show(String deviceId, String target, String mode, String client) {
        temporaryPages.remove(deviceId);
        var settings = store.settings(deviceId);
        if (target == null || !HOME.equals(target) && !order(deviceId, settings).contains(target)) target = defaultTarget(deviceId);
        if (HOME.equals(target) && interactions != null && interactions.hasEntries(deviceId)) {
            interactions.showHomeEntries(deviceId);
            generations.advanceGeneration(deviceId);
            log.info("设备主页已恢复统一应用列表: device={}, reason={}", deviceId, mode);
            return;
        }
        Foreground next = new Foreground();
        next.scene = target;
        next.mode = mode;
        if (HOME.equals(target)) {
            List<Scene> available = scenes(deviceId, settings);
            List<String> ordered = order(deviceId, settings);
            if (available.size() > 5) throw new SceneFailure("resource_limit", "场景主页最多显示 5 个场景");
            Map<String, String> routes = new LinkedHashMap<>();
            List<Map<String, Object>> items = new ArrayList<>();
            for (String id : ordered) {
                if (!displayable(deviceId, id)) continue;
                Scene scene = available.stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow();
                if (bytes(scene.name()) > 48) throw new SceneFailure("invalid_value", "场景名称超出菜单的 48 字节限制");
                String token = token();
                routes.put(token, id);
                items.add(Map.of("label", scene.name(), "token", token));
            }
            next.routes = Map.copyOf(routes);
            next.section = items.isEmpty() ? section("text_section", Map.of("title", "页面管理", "text", "暂无可用页面"))
                    : section("menu_section", Map.of("title", "选择主页面", "items", items));
            publish(deviceId, next, HOME_RULE);
        } else {
            next.ruleId = showBusiness(deviceId, target);
            next.confirmed = true;
        }
        abandon(deviceId, "cancelled");
        registry.foreground(deviceId, next);
        generations.advanceGeneration(deviceId);
        if (deploymentRuntime != null && !HOME.equals(target)) {
            deployments.find(target).ifPresent(deployment -> deploymentRuntime.executeInitialization(deployment, deviceId));
        }
    }

    private String showBusiness(String deviceId, String id) {
        var deployment = deployments.find(id).filter(value -> value.isActive()).orElseThrow(
                () -> new SceneFailure("scene_not_found", "业务场景已卸载"));
        deployment.planOf(deviceId).orElseThrow();
        String rule = configs.deploymentState(deviceId, id).stream()
                .flatMap(state -> state.config().scenes().stream())
                .filter(scene -> scene.name() == null || !scene.name().startsWith("menu-ui:"))
                .map(com.zwbd.agentnexus.sdui.v2.business.BusinessScene::id)
                .findFirst().orElse(HOME_RULE);
        String name = scenes(deviceId, store.settings(deviceId)).stream()
                .filter(scene -> id.equals(scene.id())).map(Scene::name).findFirst().orElse("业务");
        // 初始化可选，也不一定展示页面。先退出选择菜单并激活业务输入，
        // 随后的初始化显示步骤再用真实业务内容替换这张状态页。
        var selected = section("text_section", Map.of("title", "主页面", "text", "已选择：" + name));
        registry.switching(deviceId, () -> { require(views.deliver(deviceId, selected, rule)); return null; });
        return rule;
    }

    private void publish(String deviceId, Foreground foreground, String rule) {
        registry.switching(deviceId, () -> { require(views.deliver(deviceId, foreground.section, rule)); return null; });
        foreground.confirmed = true;
        foreground.ruleId = rule;
        foreground.error = null;
    }

    /** Null means no available page has ever been selected or configured. */
    private String configuredPage(String deviceId, TerminalSceneStore.Settings settings) {
        var available = scenes(deviceId, settings).stream().map(Scene::id).toList();
        return settings.order().stream().filter(available::contains).findFirst().orElse(null);
    }

    private boolean displayable(String deviceId, String id) {
        return id != null && deployments.find(id).filter(value -> value.isActive())
                .flatMap(value -> value.planOf(deviceId)).isPresent();
    }

    /** Both console configuration and terminal selection update the same persisted priority order. */
    private void selectPrimary(String deviceId, String selected) {
        if (!displayable(deviceId, selected)) throw new SceneFailure("scene_not_found", "所选页面已不可用，请返回选择页刷新");
        var previous = store.settings(deviceId);
        List<String> ordered = new ArrayList<>(order(deviceId, previous));
        if (!ordered.remove(selected)) throw new SceneFailure("scene_not_found", "所选页面已卸载");
        ordered.add(0, selected);
        var candidate = new TerminalSceneStore.Settings(true, previous.navigationTrigger(),
                ordered, previous.navigationToken());
        applySettings(deviceId, previous, candidate);
        show(deviceId, selected, "primary", null);
        log.info("终端选择主页面: device={}, scene={}", deviceId, selected);
    }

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

    private String defaultTarget(String deviceId) {
        return primaryTarget(deviceId);
    }

    private void requireManaged(String deviceId) {
        requireOnline(deviceId);
        if (!registry.enabled(deviceId)) throw new SceneFailure("scene_not_enabled", "请先在终端运行管理中启用场景管理");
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
        try {
            return tasks.submit(deviceId, "scene.operation", () -> tenant.callWith(deviceId, () -> {
                if (System.currentTimeMillis() >= deadline) throw new SceneFailure("timeout", "场景操作排队超时");
                if (!owner.equals(GlobalContext.getUserId())) throw new SceneFailure("device_not_found", "设备归属已变化");
                return action.get();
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
        temporaryPages.remove(deviceId);
        try {
            var previous = store.settings(deviceId);
            if (previous.navigationToken() == null || !previous.enabled()) {
                Set<String> occupied = new HashSet<>();
                configs.effectiveDeviceState(deviceId).ifPresent(state -> state.config().scenes().forEach(scene ->
                        scene.bindings().forEach(binding -> occupied.add(binding.triggerId()))));
                String navigation = previous.navigationTrigger();
                if (navigation == null) navigation = registry.navigationTriggers(deviceId).stream()
                        .filter(trigger -> !occupied.contains(trigger)).findFirst().orElse(null);
                var initial = new TerminalSceneStore.Settings(true, navigation,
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
            if (interactions != null && interactions.foreground(event.deviceId())) return;
            var current = registry.foreground(event.deviceId());
            if (current == null || HOME.equals(current.scene)) restorePrimary(event.deviceId(), "projection_applied");
        }));
    }

    @EventListener
    public void disconnected(com.zwbd.agentnexus.sdui.v2.session.DeviceDisconnectedEvent event) {
        tasks.execute(event.deviceId(), "scene.disconnected", () -> tenant.runWith(event.deviceId(), () -> {
            registry.foreground(event.deviceId(), null);
            temporaryPages.remove(event.deviceId());
        }));
    }

    @EventListener
    public void cleared(com.zwbd.agentnexus.sdui.v2.business.BusinessClearedEvent event) {
        if (event.reason() == com.zwbd.agentnexus.sdui.v2.business.BusinessClearedEvent.Reason.DEVICE_FORGOTTEN) {
            store.forget(event.deviceId());
            registry.forget(event.deviceId());
            return;
        }
        if (event.reason() != com.zwbd.agentnexus.sdui.v2.business.BusinessClearedEvent.Reason.RESET_REQUESTED) return;
        tasks.execute(event.deviceId(), "scene.reset.restore", () -> tenant.runWith(event.deviceId(), () -> {
            if (!registry.enabled(event.deviceId())) return;
            abandon(event.deviceId(), "interrupted");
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
                try {
                    boolean saved = page.view != null && (page.view.section() != null || page.view.image() != null
                            || page.view.canvas() != null || page.view.resourceImage() != null);
                    if (saved && (page.rule == null || HOME_RULE.equals(page.rule)
                            || page.foreground != null && displayable(device, page.foreground.scene)
                            || configs.effectiveDeviceState(device).stream().anyMatch(state -> state.config().scenes().stream().anyMatch(scene -> Objects.equals(scene.id(), page.rule))))) {
                        require(views.restore(device, page.rule, page.view).join());
                        registry.foreground(device, page.foreground);
                        temporaryPages.remove(device, page);
                    } else restorePrimary(device, "temporary_page_expired");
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
