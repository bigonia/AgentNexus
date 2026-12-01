package com.zwbd.agentnexus.sdui.v2.deploy;

import com.zwbd.agentnexus.sdui.orchestration.model.MenuInteraction;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentRuntimePort;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentSnapshot;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessRunStore;
import com.zwbd.agentnexus.sdui.orchestration.contract.InteractionTokenPort;
import com.zwbd.agentnexus.sdui.orchestration.runtime.FlowRuntimeService;
import com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan;
import com.zwbd.agentnexus.sdui.orchestration.plan.SceneDraft;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerEntry;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfig;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService;
import com.zwbd.agentnexus.sdui.v2.business.BusinessScene;
import com.zwbd.agentnexus.sdui.v2.business.ResponseStep;
import com.zwbd.agentnexus.sdui.v2.business.TriggerBinding;
import com.zwbd.agentnexus.sdui.v2.business.TriggerSource;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.v2.display.V2SystemViews;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import com.zwbd.agentnexus.sdui.orchestration.contract.ScreenOwnership;
import com.zwbd.agentnexus.sdui.orchestration.contract.ScreenOwnership.Ownership;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.Set;

/** Bridges deployment use cases to v2 session, business and display services. */
@Component
@RequiredArgsConstructor
@Slf4j
public class V2DeploymentRuntimeAdapter implements DeploymentRuntimePort {

    private final BusinessConfigService businessConfigs;
    private final com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore deployments;
    private final PrimaryViewPublisher primaryViews;
    private final DeviceConnectionRegistry connections;
    private final ScreenOwnership screenOwnership;
    private final CapabilityQueryService capabilities;
    private final FlowRuntimeService flowRuntime;
    private final BusinessRunStore runs;
    private final DeviceTenantScope tenantScope;
    private final DeviceTaskExecutor deviceTasks;
    private com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry sceneRegistry;

    @org.springframework.beans.factory.annotation.Autowired
    public void setSceneRegistry(com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry registry) { this.sceneRegistry = registry; }

    @Override
    public boolean isOnline(String deviceId) {
        return connections.isOnline(deviceId);
    }

    @Override
    public CompletableFuture<ApplyResult> apply(String deviceId, FrozenScenePlan frozenPlan, String deploymentId) {
        return deviceTasks.submit(deviceId, "deployment.apply", () -> tenantScope.callWith(deviceId, () -> {
            BusinessConfig draft = configOf(deviceId, frozenPlan);
            BusinessConfigService.Prepared issued = businessConfigs.prepareForDeployment(deviceId, draft, deploymentId, null);
            BusinessConfigService.Prepared prepared = new BusinessConfigService.Prepared(
                    groupPageBindings(issued.config(), frozenPlan), issued.issuedTokens(), issued.deploymentId());
            var target = deployments.find(deploymentId).orElseThrow();
            var replaced = deployments.activeAppliedOfDevice(deviceId).stream()
                    .filter(old -> !deploymentId.equals(old.id()) && target.businessId().equals(old.businessId())).toList();
            var replacedIds = replaced.stream().map(DeploymentSnapshot::id).collect(java.util.stream.Collectors.toSet());
            var outcome = businessConfigs.applyPrepared(deviceId, prepared, replacedIds).join();
            Map<String, Object> persisted = new java.util.LinkedHashMap<>(prepared.config().toPersisted());
            if (outcome.ok()) {
                persisted.put("appliedAt", java.time.Instant.now().toString());
                persisted.put("replacedDeploymentIds", List.copyOf(replacedIds));
                replaced.stream().map(old -> old.appliedConfigOf(deviceId).orElse(Map.of()).get("instanceOrder"))
                        .filter(java.util.Objects::nonNull).findFirst().ifPresent(order -> persisted.put("instanceOrder", order));
            }
            return new ApplyResult(outcome.ok(), outcome.error(), persisted);
        }));
    }

    private BusinessConfig groupPageBindings(BusinessConfig prepared, FrozenScenePlan plan) {
        java.util.Map<String, String> pages = new java.util.LinkedHashMap<>();
        // Menu confirmations also land on their menu page's scene; the terminal reports the item token
        // natively and does not need a rule group per item. Grouping them here keeps one scene per menu.
        plan.triggers().entries().stream()
                .filter(entry -> entry.isDevice())
                .forEach(entry -> pages.put(entry.flowKey(), entry.ui()));
        java.util.Map<String, BusinessScene> grouped = new java.util.LinkedHashMap<>();
        for (BusinessScene scene : prepared.scenes()) {
            String page = pages.get(scene.name());
            if (page == null) {
                grouped.put(scene.id(), scene);
                continue;
            }
            String id = plan.sceneIdForUi(page);
            BusinessScene previous = grouped.get(id);
            java.util.List<TriggerBinding> bindings = new java.util.ArrayList<>();
            if (previous != null) bindings.addAll(previous.bindings());
            bindings.addAll(scene.bindings());
            grouped.put(id, new BusinessScene(id, "ui:" + page, bindings));
        }
        // Unbound pages do not allocate empty rule groups.
        List<com.zwbd.agentnexus.sdui.v2.business.BusinessPage> installedPages = new java.util.ArrayList<>();
        String business = plan.triggers().businessId();
        Set<String> eligible = plan.uis().stream()
                .filter(ui -> ui.owner() == com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole.LOCAL)
                .filter(ui -> com.zwbd.agentnexus.sdui.v2.business.LocalPageLayout.preloadable(ui.template(), ui.fields()))
                .map(ui -> com.zwbd.agentnexus.sdui.orchestration.plan.SceneIdentity.pageId(business, ui.key()))
                .collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new));
        String initial = plan.initialUiOf(com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole.LOCAL)
                .map(ui -> com.zwbd.agentnexus.sdui.orchestration.plan.SceneIdentity.pageId(business, ui.key()))
                .filter(eligible::contains).orElse(eligible.stream().findFirst().orElse(null));
        Map<String, String> parents = LocalPageNavigation.parents(plan, eligible, initial);
        for (var ui : plan.uis()) {
            if (ui.owner() != com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole.LOCAL
                    || !com.zwbd.agentnexus.sdui.v2.business.LocalPageLayout.preloadable(ui.template(), ui.fields())) continue;
            Map<String, Object> body = new java.util.LinkedHashMap<>(ui.fields()); body.put("type", ui.template());
            if ("menu_section".equals(ui.template())) {
                var items = new java.util.ArrayList<Map<String, Object>>();
                for (Object raw : (List<?>) body.get("items")) {
                    Map<String, Object> item = new java.util.LinkedHashMap<>();
                    ((Map<?, ?>) raw).forEach((key, value) -> item.put(key.toString(), value));
                    if (item.get("token") instanceof String token && token.startsWith("@"))
                        item.put("token", "local:" + com.zwbd.agentnexus.sdui.orchestration.plan.SceneIdentity.menuId(token.substring(1)));
                    items.add(item);
                }
                body.put("items", items);
            }
            String id = com.zwbd.agentnexus.sdui.orchestration.plan.SceneIdentity.pageId(business, ui.key());
            var declared = com.zwbd.agentnexus.sdui.v2.business.LocalPageLayout.declare(id,
                    grouped.containsKey(plan.sceneIdForUi(ui.key())) ? plan.sceneIdForUi(ui.key()) : null, parents.get(id), body);
            installedPages.add(new com.zwbd.agentnexus.sdui.v2.business.BusinessPage(declared.pageId(), declared.sceneId(),
                    declared.backPageId(), declared.body(), declared.values(), ui.key()));
        }
        Set<String> pageIds = installedPages.stream().map(com.zwbd.agentnexus.sdui.v2.business.BusinessPage::pageId)
                .collect(java.util.stream.Collectors.toSet());
        installedPages = installedPages.stream().map(page -> page.backPageId() == null || pageIds.contains(page.backPageId()) ? page
                : new com.zwbd.agentnexus.sdui.v2.business.BusinessPage(page.pageId(), page.sceneId(), null, page.body(), page.values(), page.uiKey())).toList();
        return new BusinessConfig(prepared.deviceId(), prepared.configVersion(), List.copyOf(grouped.values()), installedPages, initial);
    }

    @Override
    public void deactivateBusiness(String deviceId, String deploymentId) {
        businessConfigs.deactivateForUninstall(deviceId, deploymentId);
    }

    @Override
    public CompletableFuture<ResetResult> uninstallInstance(String deviceId, String deploymentId) {
        return deviceTasks.submit(deviceId, "deployment.remove", () -> tenantScope.callWith(deviceId, () -> businessConfigs.uninstallInstance(deviceId, deploymentId).join())).thenApply(outcome ->
                new ResetResult(outcome.ok(), outcome.error()));
    }

    @Override
    public CompletableFuture<ResetResult> setInstanceOrder(String deviceId, String primaryInstanceId,
                                                            List<String> instanceOrder) {
        if (sceneRegistry != null && sceneRegistry.enabled(deviceId)) return CompletableFuture.completedFuture(
                new ResetResult(false, "scene_order_managed: 请在终端运行状态的场景管理中调整顺序"));
        return deviceTasks.submit(deviceId, "deployment.order", () -> tenantScope.callWith(deviceId, () -> businessConfigs.setInstanceOrder(deviceId, primaryInstanceId, instanceOrder).join())).thenApply(outcome ->
                new ResetResult(outcome.ok(), outcome.error()));
    }

    @Override
    public CompletableFuture<ResetResult> resetBusiness(String deviceId) {
        boolean resetDeclared = capabilities.schemaOf(deviceId)
                .map(schema -> schema.action(V2Names.BUSINESS_RESET))
                .map(CapabilitySchemaV2.ActionSpec::usableInRequest)
                .orElse(false);
        if (!resetDeclared) {
            return CompletableFuture.completedFuture(new ResetResult(false, "unsupported_business_reset"));
        }
        return businessConfigs.resetForUninstall(deviceId).thenApply(outcome ->
                new ResetResult(outcome.ok(), outcome.error()));
    }

    private BusinessConfig configOf(String deviceId, FrozenScenePlan frozenPlan) {
        List<BusinessScene> scenes = frozenPlan.scenes().stream()
                .map(scene -> new BusinessScene(scene.id(), scene.name(), scene.bindings().stream()
                        .map(binding -> {
                            // Menu confirmation reports directly to the platform. Its binding provides the
                            // deployment-scoped report token; physical navigation stays native.
                            boolean menu = MenuInteraction.isMenu(binding.name());
                            boolean external = binding.kind() == SceneDraft.TriggerKind.EXTERNAL;
                            // Menu selection reports via platform.interaction.report; the binding keeps the
                            // logical platform.trigger id (the Schema normalizes platform.trigger.* to it).
                            String wireTrigger = menu ? "menu.select." + com.zwbd.agentnexus.sdui.orchestration.plan.SceneIdentity.menuId(scene.name())
                                    : external ? V2Names.TRIGGER_PLATFORM_PREFIX : binding.name();
                            TriggerSource source = menu ? TriggerSource.MENU : external ? TriggerSource.PLATFORM : TriggerSource.PHYSICAL;
                            List<ResponseStep> responses = binding.responses().stream()
                                    .map(response -> new ResponseStep(
                                            SceneDraft.ACTION_INTERACTION_REPORT.equals(response.action())
                                                    ? V2Names.ACTION_PLATFORM_REPORT : response.action(),
                                            response.params()))
                                    .toList();
                            return new TriggerBinding(wireTrigger, source, null, responses, binding.reportAfter(), null);
                        }).toList()))
                .toList();
        return new BusinessConfig(deviceId, 0L, scenes);
    }

    @Override
    public boolean publishInitialView(String deviceId, Map<String, Object> section, String sceneId) {
        return deviceTasks.submit(deviceId, "deployment.view", () -> tenantScope.callWith(deviceId,
                () -> sceneRegistry != null && !sceneRegistry.allowsView(deviceId, sceneId)
                        || primaryViews.publishSection(deviceId, section, sceneId))).join();
    }

    @Override
    public boolean publishDeviceDefaultView(String deviceId) {
        return deviceTasks.submit(deviceId, "deployment.default-view", () -> tenantScope.callWith(deviceId,
                () -> sceneRegistry != null && sceneRegistry.enabled(deviceId)
                        || primaryViews.publishSection(deviceId, V2SystemViews.deviceDefault(), null))).join();
    }

    @Override
    public void assignScreenOwnership(String deviceId, String businessId, String deploymentId,
                                      String flowKey, String triggerSource) {
        if (sceneRegistry != null && sceneRegistry.enabled(deviceId)) {
            var current = sceneRegistry.foreground(deviceId);
            if (current == null || !deploymentId.equals(current.scene)) return;
        }
        screenOwnership.assign(deviceId, new Ownership(
                businessId, deploymentId, flowKey, triggerSource, LocalDateTime.now()));
    }

    @Override
    public void executeInitialization(DeploymentSnapshot deployment, String deviceId) {
        String flowKey = deployment.planOf(deviceId)
                .map(plan -> plan.triggers().initializationFlowKey()).orElse(null);
        if (flowKey == null || flowKey.isBlank()) {
            return;
        }
        // 每次平台事件都是一次独立尝试；不按部署、成功结果或进程生命周期去重。
        boolean accepted = deviceTasks.execute(deviceId, TriggerEntry.SOURCE_INITIALIZATION, () ->
                tenantScope.runWith(deviceId, () -> {
                    BusinessRunStore.Run run = runs.begin(deployment.businessId(), deployment.id(),
                            deviceId, flowKey, TriggerEntry.SOURCE_INITIALIZATION,
                            java.util.UUID.randomUUID().toString());
                    InteractionTokenPort.TokenContext token = new InteractionTokenPort.TokenContext(
                            deviceId, TriggerEntry.SOURCE_INITIALIZATION, deployment.id(), flowKey);
                    try {
                        flowRuntime.continueFlow(new FlowRuntimeService.FlowContext(
                                deviceId, deployment, flowKey, token, java.util.Map.of(),
                                run.invocationId(), run.id()));
                    } catch (RuntimeException e) {
                        String error = e.getMessage() == null || e.getMessage().isBlank()
                                ? e.getClass().getSimpleName() : e.getMessage();
                        runs.complete(run.id(), deviceId, BusinessRunStore.STATUS_FAILED,
                                null, TriggerEntry.SOURCE_INITIALIZATION, error, List.of());
                        log.warn("初始化步骤执行异常: device={}, deployment={}, flow={}, error={}",
                                deviceId, deployment.id(), flowKey, error, e);
                    }
                }));
        if (!accepted) {
            log.warn("初始化未能启动：设备任务队列已满: device={}, deployment={}, flow={}",
                    deviceId, deployment.id(), flowKey);
        }
    }
}
