package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService;
import com.zwbd.agentnexus.sdui.resource.device.LuaDeploymentService;
import com.zwbd.agentnexus.sdui.v2.display.DevicePageCatalogService;
import com.zwbd.agentnexus.sdui.workflow.WorkflowV2Actions;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reuses the durable UI release path; never silently restarts a device. */
@Service
@RequiredArgsConstructor
public class AgentPageToolService {
    private final com.zwbd.agentnexus.sdui.scene.HomeExecutionService home;
    private final ResourceCatalogService resources;
    private final LuaDeploymentService deployments;
    private final DevicePageCatalogService pages;
    private final AgentToolTransport transport;
    private final com.zwbd.agentnexus.sdui.preview.LuaAuthoringContextService contexts;
    private final com.zwbd.agentnexus.sdui.preview.LuaPreviewService previews;
    private final com.zwbd.agentnexus.sdui.preview.LuaPreviewPublicationService publication;
    private final com.fasterxml.jackson.databind.ObjectMapper mapper;

    public List<Map<String, Object>> authoringTools() {
        return List.of(
                tool("page_get_authoring_context", "获取拥有设备的静态Lua创作上下文、屏幕/API/字体/profile及原模块。不会操作设备；includeModuleSource=true读取原整包。",
                        object(Map.of("deviceId", text(128), "includeModuleSource", Map.of("type","boolean")), "deviceId"), true),
                tool("page_preview", "隔离运行完整Lua模块并返回1–4张真实PNG与缺字/溢出诊断；不操作设备。近似profile需allowApproximate=true。",
                        object(Map.of("contextId", text(36), "source", text(65536), "allowApproximate", Map.of("type","boolean"),
                                "cases", Map.of("type","array","minItems",1,"maxItems",4,"items",object(Map.of("id",text(64),"sectionType",text(128),"fields",Map.of("type","object","additionalProperties",true)),"id","sectionType","fields"))), "contextId","source","cases"), true),
                tool("page_create_module", "从已通过预览的不可变快照保存完整Lua模块。所有previewIds需同源码/context/profile并覆盖全部页面；接受近似差异及删除页面需显式确认。",
                        object(Map.of("title",text(200), "previewIds",Map.of("type","array","minItems",1,"maxItems",8,"items",text(36)),
                                "acceptApproximate",Map.of("type","boolean"), "acceptRemovedSections",Map.of("type","array","maxItems",8,"items",text(128))),"title","previewIds","acceptApproximate"),false),
                tool("page_get_module", "分段读取自己的 Lua 模块源码，供修改后创建新模块；不执行源码。offset/count 使用 Unicode 码点，默认最多4000字符；按 nextOffset 继续。",
                        object(Map.of("resourceId", text(128), "offset", integer(0, 65536), "count", integer(1, 4000)), "resourceId"), true));
    }

    public List<Map<String, Object>> executionTools() {
        return List.of(
                tool("page_report_execution", "供外部 Agent 客户端 Hook 自动上报简单执行态，不要求模型逐轮调用。startedAt 是本轮开始的毫秒时间戳，同轮所有事件保持一致；只更新前台首页，旧轮/重复消息不覆盖页面。",
                        object(Map.of("deviceId", text(128), "sessionId", text(128), "turnId", text(128),
                                "startedAt", Map.of("type", "integer", "minimum", 1),
                                "state", Map.of("type", "string", "enum", List.of("started", "completed", "failed", "interrupted")), "text", text(64)),
                                "deviceId", "sessionId", "turnId", "startedAt", "state"), false),
                tool("page_list", "查询目标设备页面可用性和快照来源，默认每页8项摘要。传 sectionType 返回单页完整字段；offset 仅用于摘要。", object(Map.of("deviceId", text(128), "sectionType", text(128), "offset", integer(0, Integer.MAX_VALUE)), "deviceId"), true),
                tool("page_list_modules", "分页列出自己的 Lua 页面模块及 resourceId，每页8项，不包含源码。", object(Map.of("deviceId", text(128), "offset", integer(0, Integer.MAX_VALUE)), "deviceId"), true),
                tool("page_deployments", "每页查询8次页面部署摘要，不含完整终端状态；传 deploymentId 精确查询完整诊断。awaiting_restart 需用户明确同意中断后单独重启；active 表示模块加载成功。", object(Map.of("deviceId", text(128), "deploymentId", text(128), "offset", integer(0, Integer.MAX_VALUE)), "deviceId"), true),
                tool("page_deploy", "持久部署模块(mode=resource)或停用自定义页面(mode=native)。不会自动重启。保留同一 requestId 重试；replaceId 仅用于替换 awaiting_restart 部署。",
                        object(Map.of("deviceId", text(128), "requestId", requestId(), "mode", Map.of("type", "string", "enum", List.of("resource", "native")), "resourceId", text(128), "replaceId", text(128)), "deviceId", "requestId", "mode"), false),
                tool("page_restart", "用户明确同意中断当前设备操作后，重启以应用指定页面部署。随后查询 page_deployments 与 page_list 核验。",
                        object(Map.of("deviceId", text(128), "deploymentId", text(128), "confirm", Map.of("type", "boolean", "enum", List.of(true))), "deviceId", "deploymentId", "confirm"), false),
                tool("page_rollback", "创建恢复发布前配置的新部署；仍需单独确认重启，不会撤销已发生的物理效果。",
                        object(Map.of("deviceId", text(128), "deploymentId", text(128), "requestId", requestId()), "deviceId", "deploymentId", "requestId"), false));
    }

    public Map<String, Object> execute(String name, Map<String, Object> args) {
        var allowed = new ArrayList<>(authoringTools());
        allowed.addAll(executionTools());
        var operation = allowed.stream().filter(t -> name.equals(t.get("name"))).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("未知页面操作"));
        AgentInputValidator.validate(args, (Map<?, ?>)operation.get("inputSchema"), "arguments");
        String device = (String) args.get("deviceId");
        Object result = switch (name) {
            case "page_report_execution" -> home.report(device, new com.zwbd.agentnexus.sdui.scene.HomeExecutionService.Report(
                    (String)args.get("sessionId"), (String)args.get("turnId"), ((Number)args.get("startedAt")).longValue(), (String)args.get("state"), (String)args.get("text")));
            case "page_get_authoring_context" -> contexts.create(device, Boolean.TRUE.equals(args.get("includeModuleSource")));
            case "page_preview" -> previews.preview((String)args.get("contextId"), (String)args.get("source"), mapper.valueToTree(args.get("cases")), Boolean.TRUE.equals(args.get("allowApproximate")));
            case "page_create_module" -> publication.save((String)args.get("title"), (List<String>)args.get("previewIds"), Boolean.TRUE.equals(args.get("acceptApproximate")), (List<String>)args.getOrDefault("acceptRemovedSections",List.of()));
            case "page_get_module" -> source(args);
            case "page_list" -> pageCatalog(args);
            case "page_list_modules" -> paged("modules", deployments.resources(device), args);
            case "page_deployments" -> {
                if (args.containsKey("deploymentId")) {
                    if (args.containsKey("offset")) throw new IllegalArgumentException("deploymentId 与 offset 不能混用");
                    yield deployments.get(device, (String)args.get("deploymentId"));
                }
                var summaries = deployments.history(device).stream().map(release -> {
                    var full = transport.normalize(release);
                    var summary = new LinkedHashMap<String, Object>();
                    for (String key : List.of("id", "deviceId", "requestId", "resourceId", "targetSha256", "title", "state", "error", "createdAt", "updatedAt")) {
                        if (full.get(key) != null) summary.put(key, full.get(key));
                    }
                    return summary;
                }).toList();
                var historyPage = paged("deployments", summaries, args);
                historyPage.put("nextAction", "使用 page_deployments(deviceId,deploymentId=条目的id) 查询单次部署完整诊断；按 nextOffset 翻页");
                historyPage.put("online", deployments.online(device));
                yield historyPage;
            }
            case "page_deploy" -> args.containsKey("replaceId")
                    ? deployments.replaceWaiting(device, (String) args.get("replaceId"), (String) args.get("requestId"), (String) args.get("mode"), (String) args.get("resourceId"))
                    : deployments.deploy(device, (String) args.get("requestId"), (String) args.get("mode"), (String) args.get("resourceId"));
            case "page_restart" -> deployments.restart(device, (String) args.get("deploymentId"), (Boolean) args.get("confirm"));
            case "page_rollback" -> deployments.rollback(device, (String) args.get("deploymentId"), (String) args.get("requestId"));
            default -> throw new IllegalArgumentException("未知页面操作");
        };
        var response = transport.normalize(result);
        if (result instanceof com.zwbd.agentnexus.sdui.resource.device.LuaDeploymentStore.Deployment release) {
            response.put("ok", !List.of("failed", "runtime_failed", "drifted").contains(release.state()));
            response.put("nextAction", switch (release.state()) {
                case "awaiting_restart" -> "配置已保存但尚未生效。用户明确同意中断当前设备操作后 page_restart(confirm=true)，再 page_deployments/page_list 核验";
                case "active" -> "模块已加载；调用 page_list 核对目标类型 available=true 后，按字段契约展示；不表示已完成物理展示验证";
                case "failed", "runtime_failed", "drifted" -> "读取 error 和终端状态；必要时 page_rollback 或部署 native，仍需单独确认重启；不要换 requestId 盲目重放";
                default -> "通过 page_deployments 查询已有部署进度；不要创建重复部署或自动重启";
            });
        } else if (name.equals("page_create_module")) {
            response.put("nextAction", "已保存预览验证的源码；核对verification后显式page_deploy。预览不是实屏验收，不自动重启");
        }
        return response;
    }

    private Map<String, Object> source(Map<String, Object> args) {
        String source;
        try { source = resources.readLuaSource((String) args.get("resourceId")); }
        catch (java.io.IOException e) { throw new IllegalStateException("页面源码读取失败", e); }
        int total = source.codePointCount(0, source.length());
        int offset = ((Number)args.getOrDefault("offset", 0)).intValue();
        int count = ((Number)args.getOrDefault("count", 4000)).intValue();
        if (offset > total) throw new IllegalArgumentException("offset 超出源码字符数量");
        int end = Math.min(offset + count, total);
        var result = new LinkedHashMap<String, Object>();
        result.put("resourceId", args.get("resourceId")); result.put("offset", offset); result.put("total", total);
        result.put("source", source.substring(source.offsetByCodePoints(0, offset), source.offsetByCodePoints(0, end)));
        if (end < total) result.put("nextOffset", end);
        result.put("nextAction", end < total ? "使用 nextOffset 继续读取；修改时保留未读取部分，不把片段当完整源码保存"
                : "获取page_get_authoring_context，修改完整源码后page_preview；全部页面样例通过再用previewIds调用page_create_module，随后显式部署");
        return result;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> pageCatalog(Map<String, Object> args) {
        var result = transport.normalize(pages.catalog((String) args.get("deviceId")));
        var all = (List<Map<String, Object>>) result.get("pages");
        if (args.containsKey("sectionType")) {
            if (args.containsKey("offset")) throw new IllegalArgumentException("sectionType 与 offset 不能混用");
            var page = all.stream().filter(p -> args.get("sectionType").equals(p.get("type"))).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("设备未声明此 sectionType"));
            result.put("pages", List.of(page));
        } else {
            var summaries = new ArrayList<Map<String, Object>>();
            for (var page : all) {
                var summary = new LinkedHashMap<>(page);
                summary.remove("fields"); summary.remove("constraints"); summaries.add(summary);
            }
            result.putAll(paged("pages", summaries, args));
            result.put("nextAction", "用 sectionType 读取目标页面完整字段；available 与 observation 判断能否实际展示");
        }
        return result;
    }

    private static Map<String, Object> paged(String key, List<?> values, Map<String, Object> args) {
        int offset = ((Number)args.getOrDefault("offset", 0)).intValue();
        if (offset > values.size()) throw new IllegalArgumentException("offset 超出结果数量");
        int end = Math.min(offset + 8, values.size());
        var result = new LinkedHashMap<String, Object>();
        result.put(key, values.subList(offset, end)); result.put("total", values.size());
        if (end < values.size()) result.put("nextOffset", end);
        return result;
    }

    private static Map<String, Object> requestId() { return Map.of("type", "string", "minLength", 8, "maxLength", 80, "pattern", "^[A-Za-z0-9_-]{8,80}$"); }
    private static Map<String, Object> integer(int min, int max) { return Map.of("type", "integer", "minimum", min, "maximum", max); }
    private static Map<String, Object> text(int max) { return Map.of("type", "string", "minLength", 1, "maxLength", max); }
    private static Map<String, Object> object(Map<String, Object> fields, String... required) { return WorkflowV2Actions.object(fields, required); }
    private static Map<String, Object> tool(String name, String description, Map<String, Object> schema, boolean readOnly) {
        return Map.of("name", name, "description", description, "inputSchema", schema, "outputSchema", AgentToolTransport.outputSchema(),
                "annotations", Map.of("readOnlyHint", readOnly, "destructiveHint", !readOnly, "openWorldHint", false));
    }
}
