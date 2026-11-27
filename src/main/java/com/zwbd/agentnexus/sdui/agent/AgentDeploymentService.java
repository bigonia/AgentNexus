package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.sdui.controller.ResourceImportJobResponse;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentManagementService;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceBindings;
import com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialService;
import com.zwbd.agentnexus.sdui.orchestration.run.BusinessRunQueryService;
import com.zwbd.agentnexus.sdui.orchestration.trigger.DeploymentFreezeService;
import com.zwbd.agentnexus.sdui.resource.device.DeviceResourceService;
import com.zwbd.agentnexus.sdui.resource.sync.ResourceSyncService;
import com.zwbd.agentnexus.sdui.v2.resource.SdInventoryReconciler;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Explicit preparation and deployment operations, separate from business editing. */
@Service
@Slf4j
@RequiredArgsConstructor
public class AgentDeploymentService {
    private final AgentDeviceService devices;
    private final DeviceResourceService resources;
    private final ResourceSyncService sync;
    private final SdInventoryReconciler inventory;
    private final DeploymentFreezeService freeze;
    private final BusinessMaterialService materials;
    private final DeploymentManagementService deployments;
    private final AgentDeploymentRequestService requests;
    private final BusinessRunQueryService runs;
    private final com.zwbd.agentnexus.sdui.orchestration.deploy.BusinessUsageQueryService usage;
    private final com.zwbd.agentnexus.sdui.orchestration.trigger.ExternalTriggerService externalTriggers;

    public record Dependency(String deviceId, String flowKey, int stepIndex, String parameter,
                             String resourceId, Object sha256, boolean ready, String reason) { }
    public record Preparation(String businessId, int revision, DeviceBindings bindings,
                              boolean ready, List<Dependency> dependencies, List<String> blockers,
                              boolean advisoryOnly) { }
    public record DeploymentResult(String requestId, String deploymentId, boolean replayed,
                                   DeploymentManagementService.InstallProjection installation,
                                   DeploymentManagementService.DeploymentStatusProjection status) {
        @com.fasterxml.jackson.annotation.JsonProperty
        public boolean ready() { return status.ready(); }
        @com.fasterxml.jackson.annotation.JsonProperty
        public String nextAction() { return status.nextAction(); }
    }

    private final com.zwbd.agentnexus.sdui.workflow.WorkflowV2AgentService workflowV2;

    public List<Map<String, Object>> tools() {
        var result = new java.util.ArrayList<Map<String, Object>>(legacyTools());
        result.addAll(workflowV2.executionTools());
        return java.util.List.copyOf(result);
    }

    private List<Map<String, Object>> legacyTools() {
        var id = Map.<String, Object>of("type", "string", "minLength", 1, "maxLength", 64);
        var device = BusinessAuthoringService.object(Map.of("deviceId", id), List.of("deviceId"));
        var job = BusinessAuthoringService.object(Map.of("deviceId", id, "jobId", id), List.of("deviceId", "jobId"));
        var deployment = BusinessAuthoringService.object(Map.of("deploymentId", id), List.of("deploymentId"));
        var requestId = Map.<String, Object>of("type", "string", "minLength", 1, "maxLength", 128);
        return List.of(
                tool("list_deployed_businesses", "列出当前账号已成功安装的业务实例及设备。", BusinessAuthoringService.object(Map.of(), List.of()), true),
                tool("get_business_instance", "读取已部署实例的冻结定义、在线状态和外部入口的 values 契约。", BusinessAuthoringService.object(Map.of("businessId", id, "deviceId", id), List.of("businessId", "deviceId")), true),
                tool("export_deployment_credential", "导出并轮换 EXTERNAL 凭据，旧凭据立即失效；请保密保存，不要每次触发重新导出。", deployment, false),
                tool("trigger_business", "按外部入口契约传入 values。必须保留稳定 idempotencyKey 重试；受理不代表运行完成，使用 get_run 查询。", BusinessAuthoringService.object(Map.of(
                        "businessId", id, "triggerName", id, "credential", Map.of("type", "string", "minLength", 1),
                        "idempotencyKey", requestId, "values", Map.of("type", "object")), List.of("businessId", "triggerName", "credential", "idempotencyKey", "values")), false),
                tool("get_run", "按 runId 查询当前账号执行结果与步骤失败详情。", BusinessAuthoringService.object(Map.of("runId", id), List.of("runId")), true),
                tool("list_deployments", "分页列出当前账号部署记录，包括已停止记录，供查询和回收。", BusinessAuthoringService.object(Map.of("page", Map.of("type", "integer", "minimum", 0), "size", Map.of("type", "integer", "minimum", 1, "maximum", 100)), List.of()), true),
                tool("uninstall_deployment", "卸载部署；离线或失败时需查询逐设备结果并重试，不表示所有终端已清理。", deployment, false),
                tool("delete_deployment", "卸载并删除部署记录；只有所有设备确认卸载后才删除，否则保留记录以便重连清理。", deployment, false),
                tool("list_devices", "列出当前账号设备及在线状态，供业务绑定。", BusinessAuthoringService.object(Map.of(), List.of()), true),
                tool("inspect_business_deployment", "对已保存修订和设备绑定编译并检查固定素材依赖；不创建部署、不传输。结果只作当前观察，正式部署重新检查。", bindingSchema(id, null), true),
                tool("get_device_resources", "读取设备当前清单和可信状态，离线或旧清单不表示可用。", device, true),
                tool("refresh_device_resources", "显式全量对账设备清单；最长等待30秒，超时可重新查询。", device, false),
                tool("sync_material", "显式提交素材同步任务；返回任务不表示传输完成或业务可部署。", BusinessAuthoringService.object(Map.of("deviceId", id, "resourceId", id), List.of("deviceId", "resourceId")), false),
                tool("get_sync_job", "查询指定设备的素材传输任务状态与错误。", job, true),
                tool("retry_sync_job", "重试失败的素材传输任务。", job, false),
                tool("cancel_sync_job", "请求取消传输；需查询任务确认清理结束，不删除完整素材。", job, false),
                tool("deploy_business", "冻结并安装已保存业务。必须提供稳定 requestId；重试相同请求返回同一部署，不重复安装；修改修订或绑定须使用新 requestId。", bindingSchema(id, requestId), false),
                tool("get_deployment_request", "按 requestId 找回已创建部署，处理请求超时或响应丢失。", BusinessAuthoringService.object(Map.of("requestId", requestId), List.of("requestId")), true),
                tool("get_deployment", "查询冻结部署及逐设备安装状态；active 仅表示记录有效，ready 和 installationState 表示安装结果。失败重试原 deploymentId，不新建部署。", deployment, true),
                tool("retry_deployment_install", "对已有部署重新安装，复用快照；会重新预检，允许逐设备部分成功。", deployment, false),
                tool("get_deployment_runs", "分页查询该部署的执行记录与步骤失败位置。", BusinessAuthoringService.object(Map.of("deploymentId", id,
                        "page", Map.of("type", "integer", "minimum", 0), "size", Map.of("type", "integer", "minimum", 1, "maximum", 100)), List.of("deploymentId")), true));
    }

    private static Map<String, Object> bindingSchema(Map<String, Object> id, Map<String, Object> requestId) {
        var properties = new java.util.LinkedHashMap<String, Object>();
        properties.put("businessId", id);
        properties.put("expectedRevision", Map.of("type", "integer", "minimum", 1));
        properties.put("localDeviceId", id);
        properties.put("targetDeviceIds", Map.of("type", "array", "items", id));
        var required = new ArrayList<>(List.of("businessId", "expectedRevision", "localDeviceId"));
        if (requestId != null) { properties.put("requestId", requestId); required.add("requestId"); }
        return BusinessAuthoringService.object(properties, required);
    }

    private static Map<String, Object> tool(String name, String description, Map<String, Object> schema, boolean readOnly) {
        return Map.of("name", name, "description", description, "inputSchema", schema,
                "outputSchema", AgentToolTransport.outputSchema(),
                "annotations", Map.of("readOnlyHint", readOnly, "destructiveHint", !readOnly, "openWorldHint", false));
    }

    @SuppressWarnings("unchecked")
    public Object execute(String operation, Map<String, Object> args) {
        if (operation.startsWith("workflow_")) return workflowV2.execution(operation, args);
        var tool = tools().stream().filter(item -> operation.equals(item.get("name"))).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("未知部署操作: " + operation));
        AgentInputValidator.validate(args, (Map<?, ?>) tool.get("inputSchema"), "arguments");
        try {
            return switch (operation) {
                case "list_deployed_businesses" -> usage.applications();
                case "get_business_instance" -> {
                    owned((String) args.get("deviceId"));
                    yield usage.instance((String) args.get("businessId"), (String) args.get("deviceId"))
                            .orElseThrow(() -> new BusinessAuthoringService.Missing("已安装实例不存在"));
                }
                case "list_deployments" -> deployments.recent(((Number) args.getOrDefault("page", 0)).intValue(), ((Number) args.getOrDefault("size", 20)).intValue());
                case "export_deployment_credential" -> deployments.exportCredential((String) args.get("deploymentId"))
                        .orElseThrow(() -> new BusinessAuthoringService.Missing("部署不存在"));
                case "trigger_business" -> {
                    var outcome = externalTriggers.accept((String) args.get("businessId"), (String) args.get("triggerName"),
                            (String) args.get("credential"), (String) args.get("idempotencyKey"), (Map<String, Object>) args.get("values"));
                    if (outcome instanceof com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerOutcome.Rejected rejected)
                        throw new OperationFailure(rejected.code(), rejected.status(), rejected.message(), rejected.details());
                    var invocation = ((com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerOutcome.Accepted) outcome).invocation();
                    if ("failed".equalsIgnoreCase(invocation.status()))
                        throw new OperationFailure("business_run_failed", 409, invocation.error(), invocation);
                    yield invocation;
                }
                case "get_run" -> runs.find((String) args.get("runId")).orElseThrow(() -> new BusinessAuthoringService.Missing("运行记录不存在"));
                case "uninstall_deployment" -> {
                    String id = (String) args.get("deploymentId");
                    requireDeployment(id).deviceIds().forEach(this::owned);
                    yield deployments.uninstall(id);
                }
                case "delete_deployment" -> {
                    String id = (String) args.get("deploymentId");
                    requireDeployment(id);
                    deployments.delete(id);
                    yield Map.of("deleted", true, "deploymentId", id);
                }
                case "list_devices" -> devices.listDevices();
                case "inspect_business_deployment" -> inspect((String) args.get("businessId"), revision(args), bindings(args));
                case "get_device_resources" -> { owned((String) args.get("deviceId")); yield resources.snapshot((String) args.get("deviceId")); }
                case "refresh_device_resources" -> refresh((String) args.get("deviceId"));
                case "sync_material" -> {
                    owned((String) args.get("deviceId"));
                    yield ResourceImportJobResponse.from(sync.ensurePresent((String) args.get("deviceId"), (String) args.get("resourceId")));
                }
                case "get_sync_job" -> {
                    owned((String) args.get("deviceId"));
                    yield ResourceImportJobResponse.from(sync.findJob((String) args.get("deviceId"), (String) args.get("jobId"))
                            .filter(value -> "transfer".equals(value.kind())).orElseThrow(() -> new BusinessAuthoringService.Missing("同步任务不存在")));
                }
                case "retry_sync_job", "cancel_sync_job" -> {
                    String device = (String) args.get("deviceId");
                    owned(device);
                    yield ResourceImportJobResponse.from(operation.equals("retry_sync_job")
                            ? sync.retry(device, (String) args.get("jobId")) : sync.cancel(device, (String) args.get("jobId")));
                }
                case "deploy_business" -> deploy((String) args.get("requestId"), (String) args.get("businessId"), revision(args), bindings(args));
                case "get_deployment_request" -> {
                    var request = requests.find((String) args.get("requestId")).orElseThrow(() -> new BusinessAuthoringService.Missing("部署请求尚未提交或不存在，请保留原 requestId 查询或重试"));
                    yield new DeploymentResult(request.requestId(), request.deploymentId(), true, null, requireDeployment(request.deploymentId()));
                }
                case "get_deployment" -> requireDeployment((String) args.get("deploymentId"));
                case "retry_deployment_install" -> {
                    String id = (String) args.get("deploymentId");
                    requireDeployment(id).deviceIds().forEach(this::owned);
                    yield deployments.install(id);
                }
                case "get_deployment_runs" -> {
                    String id = (String) args.get("deploymentId");
                    requireDeployment(id);
                    yield runs.pageOfDeployment(id, ((Number) args.getOrDefault("page", 0)).intValue(), ((Number) args.getOrDefault("size", 20)).intValue());
                }
                default -> throw new IllegalArgumentException("未知部署操作");
            };
        } catch (org.springframework.dao.TransientDataAccessException e) {
            throw new OperationFailure("concurrent_change", 409, "并发状态已变化，请保留原 requestId 查询或重试", null);
        } catch (IllegalStateException e) {
            throw new OperationFailure("state_conflict", 409, e.getMessage(), null);
        }
    }

    private static int revision(Map<String, Object> args) { return ((Number) args.get("expectedRevision")).intValue(); }

    @SuppressWarnings("unchecked")
    private DeviceBindings bindings(Map<String, Object> args) {
        DeviceBindings binding = new DeviceBindings((String) args.get("localDeviceId"), (List<String>) args.getOrDefault("targetDeviceIds", List.of()));
        owned(binding.local());
        binding.targets().forEach(this::owned);
        return binding;
    }

    private void owned(String deviceId) {
        if (!devices.ownsDevice(deviceId)) throw new BusinessAuthoringService.Missing("设备不存在或不属于当前账号");
    }

    private Preparation inspect(String businessId, int revision, DeviceBindings bindings) {
        var prepared = freeze.prepare(businessId, bindings.local(), bindings.targets(), revision);
        if (prepared.rejection() != null) throw new OperationFailure(prepared.rejection().code(),
                "edit_conflict".equals(prepared.rejection().code()) ? 409 : 422, prepared.rejection().message(), prepared.rejection());
        var dependencies = new ArrayList<Dependency>();
        var blockers = new ArrayList<String>();
        var deviceIds = new ArrayList<>(bindings.targets());
        deviceIds.add(bindings.local());
        for (String deviceId : deviceIds) {
            if (!resources.snapshot(deviceId).online()) blockers.add(deviceId + ": 设备离线");
        }
        for (var dependency : materials.dependencies(prepared.plans(), prepared.bindings())) {
            String reason = null;
            try { materials.assertReady(dependency.deviceId(), dependency.input()); }
            catch (IllegalArgumentException e) { reason = e.getMessage(); }
            dependencies.add(new Dependency(dependency.deviceId(), dependency.flowKey(), dependency.stepIndex(), dependency.parameter(),
                    dependency.input().resourceId(), dependency.input().frozen().get("sha256"), reason == null, reason));
            if (reason != null) blockers.add(dependency.deviceId() + ": " + reason);
        }
        return new Preparation(businessId, prepared.revision(), prepared.bindings(), blockers.isEmpty(), List.copyOf(dependencies), List.copyOf(blockers), true);
    }

    private Object refresh(String deviceId) {
        owned(deviceId);
        try {
            var result = inventory.reconcile(deviceId).get(30, TimeUnit.SECONDS);
            if (!result.complete()) throw new OperationFailure("inventory_refresh_failed", 409, result.reason(), result);
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OperationFailure("operation_interrupted", 409, "清单刷新等待被中断，请重新查询清单", Map.of("deviceId", deviceId));
        } catch (java.util.concurrent.TimeoutException e) {
            throw new OperationFailure("operation_timeout", 504, "清单刷新结果尚未确认，请查询设备清单", Map.of("deviceId", deviceId));
        } catch (java.util.concurrent.ExecutionException e) {
            throw new OperationFailure("inventory_refresh_failed", 409, "设备清单刷新失败，请重新查询", Map.of("deviceId", deviceId));
        }
    }

    private DeploymentResult deploy(String requestId, String businessId, int revision, DeviceBindings bindings) {
        var request = requests.freezeOnce(requestId, businessId, revision, bindings);
        if (request.replayed()) return new DeploymentResult(requestId, request.deploymentId(), true, null, requireDeployment(request.deploymentId()));
        DeploymentManagementService.InstallProjection installation;
        try { installation = deployments.install(request.deploymentId()); }
        catch (RuntimeException error) {
            log.warn("Agent 部署安装结果待查询: request={}, deployment={}", requestId, request.deploymentId());
            throw new OperationFailure("installation_result_unknown", 409, "冻结已完成，安装结果需查询；不要改用新 requestId 重复部署",
                    Map.of("requestId", requestId, "deploymentId", request.deploymentId()));
        }
        log.info("Agent 部署: account={}, request={}, business={}, deployment={}",
                com.zwbd.agentnexus.common.web.GlobalContext.getUserId(), requestId, businessId, request.deploymentId());
        return new DeploymentResult(requestId, request.deploymentId(), false, installation, requireDeployment(request.deploymentId()));
    }

    private DeploymentManagementService.DeploymentStatusProjection requireDeployment(String id) {
        return deployments.status(id).orElseThrow(() -> new BusinessAuthoringService.Missing("部署不存在或不属于当前账号"));
    }

    public static class OperationFailure extends RuntimeException {
        public final String code;
        public final int status;
        public final Object detail;
        public OperationFailure(String code, int status, String reason, Object detail) {
            super(reason == null ? code : reason);
            this.code = code;
            this.status = status;
            this.detail = detail;
        }
    }
}
