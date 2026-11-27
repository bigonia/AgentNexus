package com.zwbd.agentnexus.sdui.agent;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Stateless progressive discovery. Catalog and execution always use current authorization. */
@Service
@RequiredArgsConstructor
public class AgentMcpGateway {
    private final AgentMcpService operations;
    private final AgentPageToolService pages;
    private final AgentMcpGuide guide;
    private final BusinessAuthoringService businessAuthoring;
    private final AgentDeploymentService businessDeployment;
    private final AgentToolTransport transport;
    private final com.zwbd.agentnexus.sdui.app.api.AppAuthoringService apps;
    private final com.zwbd.agentnexus.sdui.app.installation.AppInstallationService appInstallation;
    private final com.zwbd.agentnexus.sdui.app.runtime.AppRuntimeService appRuntime;

    public List<Map<String, Object>> tools() {
        return List.of(
                tool("nexus_guide", "从用户场景开始：home 首页及外部Agent Hook接入，overview 产品地图，display 临时展示，creations 作品复用与自定义灯效/Canvas，apps 统一业务创作与安装（运行时待接通），workflow 当前自动化开发部署，business 当前Studio业务开发部署，interaction 跨端留言/按钮/菜单，custom_page Lua 页面开发部署，processing 外部处理，diagnostics 故障排查。只读，按 topic 读取。",
                        object(Map.of("topic", Map.of("type", "string", "enum", AgentMcpGuide.TOPICS))), true),
                tool("nexus_discover", "按需发现已授权能力。无参数只返回分组和数量；group/query 返回每页最多8项摘要，默认 level=use；reuse 查作品复用，custom 查创作，all 查全部；name 返回单个操作完整参数契约及调用入口。先获取契约再调用，不猜测参数。分页 offset 只用于摘要，不会自动展开全部 Schema。",
                        object(Map.of("group", text(40), "query", text(100), "name", text(100), "offset", Map.of("type", "integer", "minimum", 0), "level", Map.of("type", "string", "enum", List.of("use", "reuse", "custom", "all")))), true),
                tool("nexus_read", "执行已发现的只读操作。operation 来自 nexus_discover，arguments 必须符合该操作 inputSchema。每次检查当前权限；不接受变更操作。",
                        object(Map.of("operation", text(100), "arguments", Map.of("type", "object")), "operation", "arguments"), true),
                tool("nexus_execute", "执行已发现的变更操作，可能产生设备动作、删除数据或签发凭据。先读取 nexus_discover(name) 的契约。保持该操作要求的 requestId 和修订；失败或超时先查询已有结果。不得用来调用只读操作。",
                        object(Map.of("operation", text(100), "arguments", Map.of("type", "object")), "operation", "arguments"), false));
    }

    public Map<String, Object> execute(String name, Map<String, Object> args) {
        var entry = tools().stream().filter(t -> name.equals(t.get("name"))).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("未知 MCP 入口，请使用 nexus_guide 或 nexus_discover"));
        AgentInputValidator.validate(args, (Map<?, ?>) entry.get("inputSchema"), "arguments");
        // Even guidance checks token revocation; no per-session unlocked tool state.
        operations.access();
        return switch (name) {
            case "nexus_guide" -> guide.read((String) args.getOrDefault("topic", "overview"));
            case "nexus_discover" -> discover(args);
            case "nexus_read", "nexus_execute" -> invoke(name, args);
            default -> throw new IllegalArgumentException("未知 MCP 入口");
        };
    }

    private List<Map<String, Object>> catalog() {
        var result = new ArrayList<>(operations.tools());
        var access = operations.access();
        if (access.authoring()) result.addAll(pages.authoringTools());
        if (access.authoring()) result.addAll(apps.tools());
        if (access.authoring()) result.addAll(appInstallation.readTools());
        if (access.authoring()) result.addAll(appRuntime.readTools());
        if (access.execution()) result.addAll(appInstallation.writeTools());
        if (access.execution()) result.addAll(appRuntime.writeTools());
        if (access.execution()) result.addAll(pages.executionTools());
        if (access.authoring()) businessAuthoring.tools().stream().filter(t -> !((String)t.get("name")).startsWith("workflow_"))
                .forEach(t -> result.add(businessTool(t)));
        if (access.execution()) businessDeployment.tools().stream().filter(t -> !((String)t.get("name")).startsWith("workflow_") && !"list_devices".equals(t.get("name")) && !((String)t.get("name")).startsWith("device_"))
                .forEach(t -> result.add(businessTool(t)));
        return result.stream().sorted(Comparator.comparing(t -> (String) t.get("name"))).toList();
    }

    private Map<String, Object> discover(Map<String, Object> args) {
        var available = catalog();
        if (args.containsKey("name")) {
            if (args.size() != 1) throw new IllegalArgumentException("name 查询不能与 group/query/offset 混用");
            var operation = require(available, (String) args.get("name"));
            return Map.of("ok", true, "operation", operation, "callVia", readOnly(operation) ? "nexus_read" : "nexus_execute",
                    "invocationTemplate", Map.of("name", readOnly(operation) ? "nexus_read" : "nexus_execute", "arguments", Map.of("operation", operation.get("name"), "arguments", Map.of())),
                    "nextAction", "按 inputSchema 补全 invocationTemplate.arguments.arguments 后调用；空对象只是模板，不代表参数已填写");
        }
        String selectedLevel = (String) args.getOrDefault("level", "use");
        var visible = available.stream().filter(t -> selectedLevel.equals("all") || selectedLevel.equals(level((String) t.get("name")))).toList();
        if (!args.containsKey("group") && !args.containsKey("query")) {
            if (args.containsKey("offset")) throw new IllegalArgumentException("offset 必须与 group 或 query 一起使用");
            var groups = new java.util.TreeMap<String, Long>();
            visible.forEach(t -> groups.merge(group((String) t.get("name")), 1L, Long::sum));
            return Map.of("ok", true, "groups", groups, "total", visible.size(), "level", selectedLevel, "levels", Map.of("use", "直接使用", "reuse", "作品和素材复用", "custom", "自定义创作与部署", "all", "全部"), "access", operations.access(),
                    "nextAction", "选择 group 或 query 获取摘要；level=reuse/custom 按需展开复用或创作；name 获取一个操作的完整契约；场景流程调用 nexus_guide(topic)");
        }
        String query = ((String) args.getOrDefault("query", "")).toLowerCase(Locale.ROOT);
        String selectedGroup = (String) args.get("group");
        if (selectedGroup != null && available.stream().noneMatch(t -> selectedGroup.equals(group((String)t.get("name")))))
            throw new IllegalArgumentException("分组不存在或未授权；调用 nexus_discover() 查看当前分组");
        var matches = visible.stream().filter(t -> selectedGroup == null || selectedGroup.equals(group((String) t.get("name"))))
                .filter(t -> (t.get("name") + " " + t.get("description")).toLowerCase(Locale.ROOT).contains(query)).toList();
        int offset = ((Number) args.getOrDefault("offset", 0)).intValue();
        if (offset > matches.size()) throw new IllegalArgumentException("offset 超出结果数量");
        int end = Math.min(offset + 8, matches.size());
        var summaries = matches.subList(offset, end).stream().map(t -> Map.of("name", t.get("name"), "description", t.get("description"),
                "level", level((String) t.get("name")), "callVia", readOnly(t) ? "nexus_read" : "nexus_execute")).toList();
        var result = new LinkedHashMap<String, Object>();
        result.put("ok", true); result.put("level", selectedLevel); result.put("operations", summaries); result.put("total", matches.size());
        if (end < matches.size()) {
            result.put("nextOffset", end);
            var next = new LinkedHashMap<>(args); next.put("offset", end);
            result.put("nextDiscovery", Map.of("name", "nexus_discover", "arguments", next));
        }
        result.put("nextAction", matches.isEmpty() ? "无匹配；可用 level=all 扩大搜索，再检查分组、关键词和 access。未授权能力不可发现或调用。" : "仅对需要的操作调用 nexus_discover(name)，取得准确 inputSchema");
        return result;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> invoke(String entry, Map<String, Object> args) {
        String name = (String) args.get("operation");
        var operation = require(catalog(), name);
        if (readOnly(operation) != entry.equals("nexus_read")) throw new IllegalArgumentException("调用入口不匹配；请使用 " + (readOnly(operation) ? "nexus_read" : "nexus_execute"));
        Map<String, Object> input = (Map<String, Object>) args.get("arguments");
        AgentInputValidator.validate(input, (Map<?, ?>) operation.get("inputSchema"), "arguments");
        if (name.equals("app_install") || name.equals("app_status") || name.equals("app_control"))
            return transport.normalize(appInstallation.execute(name, input));
        if (name.equals("app_invoke") || name.equals("app_run") || name.equals("app_cancel") || name.equals("app_resume"))
            return transport.normalize(appRuntime.execute(name, input));
        if (name.startsWith("app_")) return transport.normalize(apps.execute(name, input));
        if (name.startsWith("studio_")) {
            String original = name.substring(7);
            boolean authoring = businessAuthoring.tools().stream().anyMatch(t -> original.equals(t.get("name")));
            var result = transport.normalize(authoring ? businessAuthoring.execute(original, input) : businessDeployment.execute(original, input));
            if (Boolean.TRUE.equals(result.get("deleted"))) {
                result.put("nextAction", original.equals("delete_deployment")
                        ? "部署记录已删除；无需再查询该 deploymentId。无其他部署时可用 studio_delete_business 删除定义"
                        : "业务定义已删除；需要新业务时读取 business 指南后重新创建");
            } else if (original.equals("uninstall_deployment")) {
                result.put("nextAction", "核对 devices 的逐设备卸载结果；离线或失败保留记录并重试，全部确认后可 studio_delete_deployment");
            } else if (original.equals("get_deployment_runs")) {
                result.put("nextAction", "从 runs 选择所需 runId，使用 studio_get_run 查看步骤结果；按 page/size 翻页");
            } else if (result.containsKey("runId")) {
                String status = String.valueOf(result.getOrDefault("status", ""));
                if (List.of("failed", "unknown", "cancelled", "expired").contains(status.toLowerCase(Locale.ROOT))) result.put("ok", false);
                result.put("nextAction", Boolean.TRUE.equals(result.get("terminal"))
                        ? "读取 stepSummaries 和实际确认点；unknown 先核对设备，保持原 idempotencyKey，不盲目重放"
                        : "使用 studio_get_run(runId) 查询已有业务运行，按 terminal/status 判断结束；不要调用 workflow_get_run");
            } else if (result.containsKey("deploymentId")) {
                result.put("nextAction", "使用 studio_get_deployment 核对逐设备安装和清理状态；响应丢失用原 requestId 查询 studio_get_deployment_request");
            }
            return result;
        }
        return name.startsWith("page_") ? pages.execute(name, input) : operations.execute(name, input);
    }

    private static Map<String, Object> businessTool(Map<String, Object> original) {
        var tool = new LinkedHashMap<>(original);
        tool.put("name", "studio_" + original.get("name"));
        tool.put("description", "Studio BusinessDefinition 业务体系。" + original.get("description"));
        return tool;
    }

    private static Map<String, Object> require(List<Map<String, Object>> catalog, String name) {
        return catalog.stream().filter(t -> name.equals(t.get("name"))).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("操作不存在或当前 Token 未授权；请重新发现能力"));
    }

    private static boolean readOnly(Map<String, Object> tool) {
        return tool.get("annotations") instanceof Map<?, ?> hints && Boolean.TRUE.equals(hints.get("readOnlyHint"));
    }

    private static String group(String name) {
        if (name.startsWith("app_")) return "apps";
        if (name.startsWith("interaction_")) return "interaction";
        if (List.of("list_devices", "get_device", "claim_device", "release_device", "set_volume").contains(name)) return "devices";
        if (name.startsWith("studio_")) return "business";
        if (name.startsWith("page_")) return "pages";
        if (name.startsWith("processor_") || name.startsWith("processing_")) return "processing";
        if (name.startsWith("workflow_")) return "workflow";
        if (name.startsWith("device_")) return "interaction";
        if (name.contains("creation")) return "creations";
        if (name.contains("light")) return "notification";
        if (name.contains("material") || name.equals("upload_file")) return "materials";
        if (name.contains("display") || name.contains("content") || name.contains("canvas")) return "display";
        if (name.contains("notification") || name.equals("notify") || name.equals("speak") || name.contains("playback")) return "notification";
        if (name.contains("operation")) return "diagnostics";
        return "account";
    }

    private static String level(String name) {
        if (name.equals("page_report_execution")) return "use";
        if (List.of("list_creations", "get_creation", "use_creation", "preview_creation", "list_materials", "prepare_material", "page_list", "page_list_modules", "page_get_module").contains(name)) return "reuse";
        if (name.startsWith("app_") || name.startsWith("page_") || name.startsWith("studio_") || name.startsWith("workflow_")
                || name.startsWith("interaction_") || name.startsWith("processor_") || name.startsWith("processing_")
                || List.of("set_light_frame", "play_light_sequence", "save_creation", "get_creation_contract", "preview_canvas", "add_material", "delete_material", "upload_file").contains(name)) return "custom";
        return "use";
    }

    private static Map<String, Object> text(int max) { return Map.of("type", "string", "minLength", 1, "maxLength", max); }
    private static Map<String, Object> object(Map<String, Object> fields, String... required) {
        return Map.of("type", "object", "properties", fields, "required", List.of(required), "additionalProperties", false);
    }
    private static Map<String, Object> tool(String name, String description, Map<String, Object> schema, boolean readOnly) {
        return Map.of("name", name, "description", description, "inputSchema", schema, "outputSchema", AgentToolTransport.outputSchema(),
                "annotations", Map.of("readOnlyHint", readOnly, "destructiveHint", !readOnly, "openWorldHint", false));
    }
}
