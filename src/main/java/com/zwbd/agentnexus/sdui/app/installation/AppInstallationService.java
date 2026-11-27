package com.zwbd.agentnexus.sdui.app.installation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import com.zwbd.agentnexus.sdui.agent.AgentDeviceService;
import com.zwbd.agentnexus.sdui.agent.AgentToolTransport;
import com.zwbd.agentnexus.sdui.app.definition.AppDefinitionStore;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Unified installation: freeze a revision with role bindings and record per-device readiness. */
@Service
@RequiredArgsConstructor
public class AppInstallationService {
    private final AppDefinitionStore definitions;
    private final AppInstallationStore installations;
    private final AgentDeviceService devices;
    private final CapabilityQueryService capabilities;
    private final ObjectMapper mapper;

    private static final Map<String, Object> ID = Map.of("type", "string", "minLength", 1, "maxLength", 128);

    public List<Map<String, Object>> readTools() {
        return List.of(tool("app_status", "查询统一业务的安装：冻结修订、角色绑定、启用状态与逐设备就绪/失败。", object(Map.of("installationId", ID), "installationId"), true));
    }

    public List<Map<String, Object>> writeTools() {
        return List.of(
                tool("app_install", "冻结业务修订并绑定逻辑角色到设备，校验归属与页面模板能力，返回可查询安装。终端的规则下沉与运行时执行仍待后续接通。",
                        object(Map.of("appId", ID, "revision", Map.of("type", "integer", "minimum", 1),
                                "roleBindings", Map.of("type", "object"), "requestId", Map.of("type", "string", "maxLength", 128)),
                                "appId", "roleBindings"), false),
                tool("app_control", "对安装执行 enable、disable 或 uninstall；open 需运行时，尚未接通。",
                        object(Map.of("installationId", ID, "action", Map.of("type", "string", "enum", List.of("enable", "disable", "open", "uninstall"))),
                                "installationId", "action"), false));
    }

    public Object execute(String name, Map<String, Object> args) {
        return switch (name) {
            case "app_install" -> install(args);
            case "app_status" -> status((String) args.get("installationId"));
            case "app_control" -> control((String) args.get("installationId"), (String) args.get("action"));
            default -> throw new IllegalArgumentException("未知统一业务安装操作");
        };
    }

    private Map<String, Object> install(Map<String, Object> args) {
        String appId = (String) args.get("appId");
        Integer revision = args.get("revision") instanceof Number n ? n.intValue() : null;
        String requestId = args.get("requestId") instanceof String s && !s.isBlank() ? s : null;
        @SuppressWarnings("unchecked")
        Map<String, Object> rawBindings = (Map<String, Object>) args.get("roleBindings");
        if (rawBindings == null || rawBindings.isEmpty()) throw new OperationFailure("invalid_bindings", 400, "roleBindings 必须至少绑定一个角色", null);
        Map<String, String> bindings = new LinkedHashMap<>();
        rawBindings.forEach((role, device) -> {
            if (device instanceof String d && !d.isBlank()) bindings.put(role, d);
            else throw new OperationFailure("invalid_bindings", 400, "角色 " + role + " 必须绑定设备 ID", null);
        });

        var definition = definitions.get(appId, revision);
        JsonNode roles = definition.definition().path("roles");
        if (!roles.isObject() || roles.isEmpty()) throw new OperationFailure("invalid_definition", 400, "定义缺少 roles", null);
        Set<String> declared = new LinkedHashSet<>();
        roles.fieldNames().forEachRemaining(declared::add);
        if (!bindings.keySet().equals(declared)) {
            throw new OperationFailure("invalid_bindings", 400, "roleBindings 必须且只能覆盖定义声明的角色 " + declared, null);
        }

        if (requestId != null) {
            var existing = installations.byRequestId(GlobalContext.getUserId(), requestId);
            if (existing != null) {
                if (existing.appId().equals(appId) && existing.revision() == definition.revision()
                        && installations.roleBindings(existing).equals(bindings)) {
                    return summary(existing, "requestId 已用于同一安装，返回原结果");
                }
                throw new OperationFailure("request_conflict", 409, "requestId 已用于不同安装，请使用新的 requestId", null);
            }
        }

        List<AppInstallationStore.DeviceState> devices = new ArrayList<>();
        for (var binding : bindings.entrySet()) {
            devices.add(validateDevice(binding.getKey(), binding.getValue(), definition.definition()));
        }
        JsonNode initialState = definition.definition().has("initialState")
                ? definition.definition().path("initialState") : mapper.createObjectNode();
        var saved = installations.create(null, GlobalContext.getUserId(), appId, definition.revision(), requestId, bindings, initialState, devices);
        return summary(saved, "安装已冻结；终端规则下沉待后续接通，可用 app_invoke 运行外部入口");
    }

    private AppInstallationStore.DeviceState validateDevice(String role, String deviceId, JsonNode definition) {
        if (!devices.ownsDevice(deviceId)) return new AppInstallationStore.DeviceState(deviceId, role, "failed", "设备不存在或不属于当前账号");
        CapabilitySchemaV2 schema = capabilities.schemaOf(deviceId).orElse(null);
        if (schema == null) return new AppInstallationStore.DeviceState(deviceId, role, "failed", "设备能力 Schema 尚未同步");
        var sectionTypes = schema.surface() == null || schema.surface().ui() == null ? Set.<String>of() : Set.copyOf(schema.surface().ui().sectionTypes());
        for (var view : definition.path("views")) {
            if (!role.equals(view.path("role").asText())) continue;
            String type = view.path("sectionType").asText();
            if (type.startsWith("custom.")) continue; // Lua 页面由 page_* 部署，安装时另行检查
            if (!sectionTypes.contains(type)) return new AppInstallationStore.DeviceState(deviceId, role, "failed",
                    "设备未声明支持页面模板 " + type);
        }
        return new AppInstallationStore.DeviceState(deviceId, role, "ready", null);
    }

    private Map<String, Object> status(String installationId) {
        var installation = installations.get(GlobalContext.getUserId(), installationId);
        return summary(installation, null);
    }

    private Map<String, Object> control(String installationId, String action) {
        return switch (action) {
            case "enable" -> summary(installations.setEnabled(GlobalContext.getUserId(), installationId, true), "已启用");
            case "disable" -> summary(installations.setEnabled(GlobalContext.getUserId(), installationId, false), "已禁用");
            case "open" -> throw new OperationFailure("open_not_ready", 409, "open 需切换前台并执行 open 入口，尚未接通；可用 app_invoke 运行具名操作", null);
            case "uninstall" -> summary(installations.uninstall(GlobalContext.getUserId(), installationId), "已卸载");
            default -> throw new IllegalArgumentException("action 必须为 enable、disable、open 或 uninstall");
        };
    }

    private Map<String, Object> summary(AppInstallationStore.Installation installation, String notice) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("installationId", installation.id());
        result.put("appId", installation.appId());
        result.put("revision", installation.revision());
        result.put("enabled", installation.enabled());
        result.put("status", installation.status());
        result.put("roleBindings", installations.roleBindings(installation));
        result.put("state", installation.state());
        result.put("devices", installations.devices(installation.id()).stream().map(d -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("deviceId", d.deviceId()); row.put("role", d.role()); row.put("status", d.status());
            if (d.error() != null) row.put("error", d.error());
            return row;
        }).toList());
        result.put("terminalRulesInstalled", false);
        result.put("runtimeReady", false);
        if (notice != null) result.put("notice", notice);
        result.put("nextAction", installation.enabled()
                ? "安装已冻结且角色/能力已校验；终端规则下沉与统一运行时（app_invoke/app_run）尚未接通"
                : "安装已禁用；可 app_control(action=enable) 重新启用");
        return result;
    }

    private static Map<String, Object> object(Map<String, Object> properties, String... required) {
        return Map.of("type", "object", "properties", properties, "required", List.of(required), "additionalProperties", false);
    }

    private static Map<String, Object> tool(String name, String description, Map<String, Object> schema, boolean readOnly) {
        return Map.of("name", name, "description", description, "inputSchema", schema, "outputSchema", AgentToolTransport.outputSchema(),
                "annotations", Map.of("readOnlyHint", readOnly, "destructiveHint", !readOnly, "openWorldHint", false));
    }
}
