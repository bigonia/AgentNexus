package com.zwbd.agentnexus.sdui.app.installation;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import com.zwbd.agentnexus.sdui.agent.AgentDeviceService;
import com.zwbd.agentnexus.sdui.agent.AgentToolTransport;
import com.zwbd.agentnexus.sdui.app.definition.AppDefinitionStore;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.*;

@Service
@RequiredArgsConstructor
public class AppDeviceService {
    private final AgentDeviceService devices;
    private final AppInstallationStore installations;
    private final AppInstallationService installation;
    private final AppDefinitionStore definitions;
    private final TerminalSceneStore navigation;
    private final AppTerminalService terminal;
    private final com.zwbd.agentnexus.sdui.scene.TerminalSceneService scenes;
    private final com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService capabilities;
    private static final Map<String, Object> ID = Map.of("type", "string", "minLength", 1, "maxLength", 128);

    public List<Map<String, Object>> tools(boolean readOnly) {
        if (readOnly) return List.of(
                tool("app_device_apps", "查询设备的统一安装、排序及首页选择。", object(Map.of("deviceId", ID), "deviceId"), true),
                tool("app_device_inputs", "读取设备真实按键触发与可配置性；业务绑定须避开系统键和原生菜单导航。", object(Map.of("deviceId", ID), "deviceId"), true));
        return List.of(tool("app_device_configure", "设置统一应用排序和首页。order包含设备全部安装；省略homeInstallationId使用系统首页。",
                        object(Map.of("deviceId", ID, "homeInstallationId", ID, "order", Map.of("type", "array", "items", ID)), "deviceId", "order"), false),
                tool("app_device_show", "在设备显示统一应用选择页。", object(Map.of("deviceId", ID), "deviceId"), false));
    }

    public Object execute(String name, Map<String, Object> args) {
        String device = (String) args.get("deviceId"); owns(device);
        return switch (name) {
            case "app_device_apps" -> list(device);
            case "app_device_inputs" -> capabilities.schemaOf(device).map(schema -> Map.of("deviceId", device, "triggers", schema.triggers())).orElseThrow(() -> new OperationFailure("capability_unavailable", 409, "能力尚未同步", null));
            case "app_device_configure" -> {
                @SuppressWarnings("unchecked") var order = (List<String>) args.get("order");
                yield configure(device, (String) args.get("homeInstallationId"), order);
            }
            case "app_device_show" -> scenes.enter(device, "apps", false);
            default -> throw new IllegalArgumentException("未知统一设备应用操作");
        };
    }

    public Map<String, Object> list(String device) {
        owns(device);
        String owner = GlobalContext.getUserId();
        var order = navigation.settings(device).order();
        var installed = new ArrayList<>(installations.forDevice(owner, device));
        installed.sort(Comparator.comparingInt(app -> { int position = order.indexOf(app.id()); return position < 0 ? Integer.MAX_VALUE : position; }));
        List<Map<String, Object>> apps = installed.stream().map(app -> {
            @SuppressWarnings("unchecked") Map<String, Object> summary = new LinkedHashMap<>((Map<String, Object>) installation.execute("app_status", Map.of("installationId", app.id())));
            summary.put("name", definitions.get(app.appId(), app.revision()).definition().path("name").asText());
            summary.put("canBeHome", app.enabled() && installations.runtimeReady(app.id()) && installations.projection(app.id(), device).path("config").has("initial_page_id"));
            return summary;
        }).toList();
        Map<String, Object> result = new LinkedHashMap<>(); result.put("apps", apps); result.put("homeInstallationId", terminal.home(device));
        return result;
    }

    public Object configure(String device, String home, List<String> order) {
        owns(device);
        var installed = installations.forDevice(GlobalContext.getUserId(), device);
        Set<String> ids = new HashSet<>(); installed.forEach(app -> ids.add(app.id()));
        if (order == null || !ids.equals(new HashSet<>(order)) || order.size() != ids.size())
            throw new OperationFailure("invalid_order", 400, "顺序须包含此设备全部安装且不重复", null);
        if (home != null) {
            var app = installed.stream().filter(value -> value.id().equals(home) && value.enabled() && installations.runtimeReady(value.id())).findFirst()
                    .orElseThrow(() -> new OperationFailure("invalid_home", 400, "首页须为此设备已启用安装", null));
            if (!installations.projection(app.id(), device).path("config").has("initial_page_id"))
                throw new OperationFailure("invalid_home", 400, "首页须包含可恢复的固定原生页面", null);
        }
        var previous = navigation.settings(device);
        navigation.configureApps(device, GlobalContext.getUserId(), new TerminalSceneStore.Settings(previous.enabled(), null, order, previous.navigationToken()), home);
        return list(device);
    }

    private void owns(String device) {
        if (!devices.ownsDevice(device)) throw new OperationFailure("device_not_found", 404, "设备不存在或不属于当前账号", null);
    }
    private static Map<String, Object> object(Map<String, Object> fields, String... required) {
        return Map.of("type", "object", "properties", fields, "required", List.of(required), "additionalProperties", false);
    }
    private static Map<String, Object> tool(String name, String description, Map<String, Object> schema, boolean readOnly) {
        return Map.of("name", name, "description", description, "inputSchema", schema, "outputSchema", AgentToolTransport.outputSchema(),
                "annotations", Map.of("readOnlyHint", readOnly, "destructiveHint", !readOnly, "openWorldHint", false));
    }

}
