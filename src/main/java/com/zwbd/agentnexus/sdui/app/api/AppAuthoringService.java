package com.zwbd.agentnexus.sdui.app.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.agent.AgentInputValidator;
import com.zwbd.agentnexus.sdui.agent.AgentToolTransport;
import com.zwbd.agentnexus.sdui.app.definition.AppDefinitionCompiler;
import com.zwbd.agentnexus.sdui.app.definition.AppDefinitionStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class AppAuthoringService {
    private final AppDefinitionCompiler compiler;
    private final AppDefinitionStore store;
    private final ObjectMapper mapper;
    private static final Map<String, Object> ID = Map.of("type", "string", "minLength", 1, "maxLength", 128);

    public List<Map<String, Object>> tools() {
        var candidate = object(Map.of("appId", ID, "expectedRevision", Map.of("type", "integer", "minimum", 0), "definition", Map.of("type", "object")), "expectedRevision", "definition");
        return List.of(
                tool("app_contract", "读取统一业务创作契约。使用统一定义、不可变修订、终端安装与串行运行，不接受旧工作流 JSON。", object(Map.of(
                        "section", Map.of("type", "string", "enum", List.of("overview", "schema", "actions", "action", "example")), "action", ID)), true),
                tool("app_review", "校验完整定义、类型引用、页面及入口，分析连续本机前缀；不保存，不下发，未检查真实设备和资源副本。", object(Map.of("definition", Map.of("type", "object")), "definition"), true),
                tool("app_save", "保存统一定义的不可变修订。新建 expectedRevision=0 可省略 appId，更新必须指定 appId 和原修订；不安装。", candidate, false),
                tool("app_list", "分页查询自己的统一业务草稿，每页20项。", object(Map.of("offset", Map.of("type", "integer", "minimum", 0, "maximum", 100000))), true),
                tool("app_get", "获取自己的业务定义；可指定历史修订。", object(Map.of("appId", ID, "revision", Map.of("type", "integer", "minimum", 1)), "appId"), true));
    }

    public Object execute(String name, Map<String, Object> args) {
        var tool = tools().stream().filter(t -> name.equals(t.get("name"))).findFirst().orElseThrow(() -> new IllegalArgumentException("未知统一业务操作"));
        AgentInputValidator.validate(args, (Map<?, ?>) tool.get("inputSchema"), "arguments");
        return switch (name) {
            case "app_contract" -> contract((String) args.getOrDefault("section", "overview"), (String) args.get("action"));
            case "app_review" -> compiler.review(mapper.valueToTree(args.get("definition")));
            case "app_save" -> {
                int expected = ((Number) args.get("expectedRevision")).intValue();
                String id = (String) args.get("appId");
                if (expected > 0 && id == null) throw new IllegalArgumentException("修改必须指定 appId");
                var definition = mapper.valueToTree(args.get("definition"));
                var review = compiler.review(definition);
                if (!review.ok()) yield review;
                var saved = store.save(id, expected, definition);
                yield Map.of("ok", true, "appId", saved.appId(), "revision", saved.revision(), "definition", saved.definition(), "phase", "draft", "installed", false,
                        "nextAction", "定义已保存；app_install 冻结安装，检查 app_status 后使用 app_control(action=open) 或 app_invoke");
            }
            case "app_list" -> {
                int offset = ((Number) args.getOrDefault("offset", 0)).intValue();
                var rows = store.list(offset); var result = new LinkedHashMap<String, Object>();
                result.put("apps", rows.stream().limit(20).toList()); result.put("phase", "draft");
                if (rows.size() > 20) result.put("nextOffset", offset + 20);
                yield result;
            }
            case "app_get" -> store.get((String) args.get("appId"), args.containsKey("revision") ? ((Number) args.get("revision")).intValue() : null);
            default -> throw new IllegalArgumentException("未知统一业务操作");
        };
    }

    private Object contract(String section, String action) {
        return switch (section) {
            case "schema" -> resource("app-definition.schema.json");
            case "example" -> resource("app-example.json");
            case "actions" -> Map.of("actions", compiler.actionCatalogue().keySet(), "nextAction", "section=action 并指定 action 按需读取参数");
            case "action" -> {
                var spec = compiler.actionCatalogue().get(action);
                if (spec == null) throw new IllegalArgumentException("请指定 section=actions 返回的动作名称");
                yield Map.of("action", action, "contract", spec);
            }
            default -> Map.of("model", "App schemaVersion=1", "phase", "unified", "tools", List.of("app_review", "app_save", "app_list", "app_get", "app_install", "app_status", "app_control", "app_invoke", "app_run"),
                    "structure", List.of("roles 仅声明逻辑角色，安装时绑定设备", "views 使用 role、sectionType、fields；原生页面可声明 backPageId，指向同角色已显示的上一级；短按 C 返回；Lua 沿用 custom.* 和 page_* 部署", "operations 声明输入输出和顺序 steps；入口将 input/event 映射给操作", "entries 支持 button/menu/external/open；菜单按 value 分别配置入口", "page.open 通过固定 pageId 打开页面；fields 可引用当前运行数据", "stateSchema 与 initialState 显式声明跨次交互状态"),
                    "limits", Map.of("steps", 64, "roles", 8, "views", 16, "conditionDepth", 4, "operationDepth", 8),
                    "execution", "安装冻结页面与规则；固定页面连续前缀在本机执行，其他步骤按安装 FIFO 运行；处理器显式续接", "nextAction", "先按需读取契约，再 app_review/app_save/app_install；app_status 核对逐设备终端结果");
        };
    }

    private Object resource(String name) {
        try (var stream = getClass().getResourceAsStream("/app/" + name)) {
            if (stream == null) throw new IllegalStateException("统一业务契约缺失");
            return mapper.readTree(stream);
        } catch (java.io.IOException e) { throw new IllegalStateException("无法读取业务契约", e); }
    }

    private static Map<String, Object> object(Map<String, Object> properties, String... required) {
        return Map.of("type", "object", "properties", properties, "required", List.of(required), "additionalProperties", false);
    }
    private static Map<String, Object> tool(String name, String description, Map<String, Object> schema, boolean readOnly) {
        return Map.of("name", name, "description", description, "inputSchema", schema, "outputSchema", AgentToolTransport.outputSchema(),
                "annotations", Map.of("readOnlyHint", readOnly, "destructiveHint", false, "openWorldHint", false));
    }
}
