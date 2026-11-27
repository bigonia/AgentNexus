package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.sdui.v2.capability.ButtonPresentation;
import com.zwbd.agentnexus.sdui.capability.contract.TriggerSourceCatalog;
import com.zwbd.agentnexus.sdui.orchestration.definition.BusinessDefinitionApplicationService;
import com.zwbd.agentnexus.sdui.orchestration.definition.BusinessDefinitionEditConflictException;
import com.zwbd.agentnexus.sdui.orchestration.diagnostics.BusinessDiagnosticsService;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinitionCodec;
import com.zwbd.agentnexus.sdui.orchestration.ui.UiTemplateCatalog;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Shared HTTP/MCP authoring use cases. Candidates never change devices or deployments. */
@Service
@Slf4j
@RequiredArgsConstructor
public class BusinessAuthoringService {
    private final BusinessDefinitionApplicationService definitions;
    private final BusinessDiagnosticsService diagnostics;
    private final ResourceCatalogService materials;
    private final UiTemplateCatalog templates;
    private final TriggerSourceCatalog triggers;
    private final AgentDeviceService devices;

    public record Change(String path, String operation, Object before, Object after) { }
    public record Review(String businessId, int revision, boolean revisionMatches,
                         Map<String, Object> definition, List<Change> changes,
                         BusinessDiagnosticsService.ValidationDiagnostics validation,
                         boolean deviceCompatibilityChecked) { }

    private final com.zwbd.agentnexus.sdui.workflow.WorkflowV2AgentService workflowV2;

    public List<Map<String, Object>> tools() {
        var result = new java.util.ArrayList<Map<String, Object>>(legacyTools());
        result.addAll(workflowV2.authoringTools());
        return java.util.List.copyOf(result);
    }

    private List<Map<String, Object>> legacyTools() {
        Map<String, Object> id = Map.of("type", "string", "minLength", 1, "maxLength", 64);
        Map<String, Object> candidate = object(Map.of("businessId", id,
                "expectedRevision", Map.of("type", "integer", "minimum", 0),
                "definition", definitionSchema()), List.of("businessId", "expectedRevision", "definition"));
        return List.of(
                tool("list_businesses", "列出当前账号已保存业务及修订号。", object(Map.of(), List.of())),
                tool("delete_business", "删除业务定义；存在部署记录时拒绝，须先卸载并删除部署记录。", object(Map.of("businessId", id), List.of("businessId"))),
                tool("get_business", "读取完整定义与修订号；不含浏览器未保存草稿。", object(Map.of("businessId", id), List.of("businessId"))),
                tool("get_authoring_contract", "按 section 渐进读取 Studio 业务契约，默认 overview。schema 定义结构，actions 动作名称，action 单个动作，templates 页面名称，template 单页字段，triggers 触发源，rules 规则。", object(Map.of(
                        "section", Map.of("type", "string", "enum", List.of("overview", "schema", "actions", "action", "templates", "template", "triggers", "rules")), "template", id, "deviceId", id, "action", Map.of("type", "string", "minLength", 1)), List.of())),
                tool("list_materials", "按参数类型查询当前账号固定素材；文本等类型返回空列表。", object(Map.of(
                        "valueType", Map.of("type", "string", "minLength", 1)), List.of("valueType"))),
                tool("get_material", "读取素材详情；存在不表示已同步到设备。", object(Map.of("resourceId", id), List.of("resourceId"))),
                tool("review_business", "校验完整候选，返回规范定义、结构化差异及修订冲突；不保存，不部署。", candidate),
                tool("save_business", "按 expectedRevision 保存完整候选，零表示新建；再次校验，错误或冲突拒绝保存。不会部署或修改设备。", candidate));
    }

    @SuppressWarnings("unchecked")
    public Object execute(String operation, Map<String, Object> args) {
        if (operation.startsWith("workflow_")) return workflowV2.author(operation, args);
        var tool = tools().stream().filter(item -> operation.equals(item.get("name"))).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("未知编辑操作: " + operation));
        AgentInputValidator.validate(args, (Map<?, ?>) tool.get("inputSchema"), "arguments");
        return switch (operation) {
            case "delete_business" -> {
                try { yield Map.of("deleted", definitions.delete((String) args.get("businessId"))); }
                catch (IllegalStateException e) { throw new IllegalArgumentException(e.getMessage(), e); }
            }
            case "list_businesses" -> definitions.list();
            case "get_business" -> definitions.find((String) args.get("businessId"))
                    .orElseThrow(() -> new Missing("业务不存在"));
            case "list_materials" -> materials.list((String) args.get("valueType"));
            case "get_material" -> materials.find((String) args.get("resourceId"))
                    .orElseThrow(() -> new Missing("素材不存在"));
            case "get_authoring_contract" -> contract((String) args.get("deviceId"), (String) args.get("action"), (String) args.get("section"), (String) args.get("template"));
            case "review_business", "save_business" -> {
                String id = (String) args.get("businessId");
                int revision = ((Number) args.get("expectedRevision")).intValue();
                var review = review(id, revision, (Map<String, Object>) args.get("definition"));
                if ("review_business".equals(operation)) yield review;
                if (!review.revisionMatches()) throw new BusinessDefinitionEditConflictException(id);
                if (!review.validation().ok()) throw new InvalidCandidate(review);
                var saved = definitions.save(id, revision, review.definition(), "agent");
                log.info("Agent 保存业务: account={}, business={}, revision={}",
                        com.zwbd.agentnexus.common.web.GlobalContext.getUserId(), id, saved.revision());
                yield saved;
            }
            default -> throw new IllegalArgumentException("未知编辑操作");
        };
    }

    private Map<String, Object> contract(String deviceId, String action, String section, String template) {
        if (deviceId != null && !devices.ownsDevice(deviceId)) throw new Missing("设备不存在或不属于当前账号");
        String selected = section != null ? section : action != null ? "action" : "overview";
        switch (selected) {
            case "schema": return Map.of("definitionSchema", definitionSchema());
            case "actions": return Map.of("actions", diagnostics.actions(deviceId).actions().stream()
                    .map(com.zwbd.agentnexus.sdui.orchestration.diagnostics.BusinessDiagnosticsService.ActionProjection::action).sorted().toList());
            case "action": {
                if (action == null) throw new IllegalArgumentException("section=action 需要 action 名称");
                return Map.of("action", diagnostics.action(action, deviceId).orElseThrow(() -> new Missing("动作不存在或设备不支持")));
            }
            case "templates", "template": {
                var available = deviceId == null ? templates.all() : templates.forDevice(deviceId);
                if (selected.equals("templates")) return Map.of("templates", available.keySet().stream().sorted().toList());
                if (template == null || !available.containsKey(template)) throw new IllegalArgumentException("请指定设备支持的 template");
                return Map.of("template", available.get(template));
            }
            case "triggers": return Map.of("triggers", triggers.sources(), "buttonPresentation", ButtonPresentation.contract());
            case "rules": break;
            default: return Map.of("model", "Studio BusinessDefinition，与 workflow V2 不兼容",
                    "buttonPresentation", ButtonPresentation.contract(),
                    "sections", List.of("schema", "actions", "action", "templates", "template", "triggers", "rules"),
                    "lifecycle", List.of("按需读取schema、单个action/template和rules", "review_business -> save_business", "inspect_business_deployment -> 必要时sync_material/get_sync_job -> deploy_business", "get_deployment 核对逐设备安装；get_run查询执行"),
                    "nextAction", "MCP中的这些操作使用studio_前缀，通过nexus_discover(name)读取参数契约");
        }
        return Map.of("catalogInputs", Map.of("audio.play", Map.of("source", "audio", "audio", "audio"), "image.show", Map.of("image", "image")), "rules", List.of("初始化使用 entry.kind=initialization，可选且唯一，列表位置无初始化语义。",
                        "devices 只声明 local 或 local+target；交互模式自动镜像。",
                        "参数使用字面量、@name 运行产物引用或 {source:catalog,resourceId:...} 固定素材引用。",
                        "produces 使用输出槽名到 @name 的映射；运行产物共享不代表运行时必定已有值。",
                        "固定素材仅用于图片/音频内容参数，不用于文本字段；客户端不得提供 frozen 或 field。",
                        "steps 顺序就是执行顺序，不支持分支或循环。",
                        "结构校验不检查设备资源就绪；保存不部署，已部署快照不随草稿变化。"));
    }

    /** The server-side draft generator has no discovery loop, so supply its required context explicitly. */
    public Map<String, Object> editorContract() {
        return Map.of("buttonPresentation", ButtonPresentation.contract(), "definitionSchema", definitionSchema(), "actions", diagnostics.actions(null),
                "sections", templates.all(), "triggers", triggers.sources(), "rules", contract(null, null, "rules", null));
    }

    public Review review(String id, int revision, Map<String, Object> payload) {
        if (revision < 0) throw new IllegalArgumentException("expectedRevision 必须非负");
        var source = new LinkedHashMap<>(payload);
        if (source.containsKey("id") && !id.equals(source.get("id"))) throw new IllegalArgumentException("definition.id 必须与 businessId 一致");
        rejectFrozen(source);
        source.put("id", id);
        var model = BusinessDefinitionCodec.fromMap(source);
        // The editor enables mirror for interaction mode; both entry points save the same semantics.
        source.put("mirror", model.devices().declaresTarget());
        var canonical = BusinessDefinitionCodec.toMap(BusinessDefinitionCodec.fromMap(source));
        assertNoDiscardedFields(source, canonical, "definition");
        var existing = definitions.find(id);
        int actual = existing.map(BusinessDefinitionApplicationService.Detail::revision).orElse(0);
        var changes = new ArrayList<Change>();
        diff("", existing.map(BusinessDefinitionApplicationService.Detail::definition).orElse(Map.of()), canonical, changes);
        return new Review(id, actual, actual == revision, canonical, List.copyOf(changes),
                diagnostics.validateDraft(id, canonical, 0, 0), false);
    }

    /** The codec is deliberately permissive for the editor; never silently drop Agent intent. */
    private static void assertNoDiscardedFields(Object input, Object canonical, String path) {
        if (input instanceof Map<?, ?> a && canonical instanceof Map<?, ?> b) {
            for (var entry : a.entrySet()) {
                if (!b.containsKey(entry.getKey())) {
                    if (entry.getValue() instanceof Map<?, ?> empty && empty.isEmpty()
                            && List.of("with", "bind", "produces", "valueDescriptions").contains(entry.getKey())) continue;
                    throw new IllegalArgumentException(path + "." + entry.getKey() + " 不适用于当前配置");
                }
                assertNoDiscardedFields(entry.getValue(), b.get(entry.getKey()), path + "." + entry.getKey());
            }
        } else if (input instanceof List<?> a && canonical instanceof List<?> b) {
            for (int i = 0; i < a.size(); i++) assertNoDiscardedFields(a.get(i), b.get(i), path + "[" + i + "]");
        }
    }

    private static void rejectFrozen(Object value) {
        if (value instanceof Map<?, ?> map) {
            if ("catalog".equals(map.get("source")) && (map.containsKey("frozen") || map.containsKey("field"))) {
                throw new IllegalArgumentException("素材引用只接受 source 与 resourceId，不接受 frozen 或 field");
            }
            map.values().forEach(BusinessAuthoringService::rejectFrozen);
        } else if (value instanceof List<?> list) list.forEach(BusinessAuthoringService::rejectFrozen);
    }

    public static List<Change> compare(Map<String, Object> before, Map<String, Object> after) {
        var changes = new ArrayList<Change>();
        diff("", before, after, changes);
        return List.copyOf(changes);
    }

    private static void diff(String path, Object before, Object after, List<Change> changes) {
        if (Objects.equals(before, after)) return;
        if (before instanceof Map<?, ?> a && after instanceof Map<?, ?> b) {
            var keys = new LinkedHashSet<Object>(a.keySet());
            keys.addAll(b.keySet());
            for (Object key : keys) {
                String child = path + "/" + key.toString().replace("~", "~0").replace("/", "~1");
                if (!a.containsKey(key)) changes.add(new Change(child, "add", null, b.get(key)));
                else if (!b.containsKey(key)) changes.add(new Change(child, "remove", a.get(key), null));
                else diff(child, a.get(key), b.get(key), changes);
            }
        } else if (before instanceof List<?> a && after instanceof List<?> b) {
            for (int i = 0; i < Math.max(a.size(), b.size()); i++) {
                if (i >= a.size()) changes.add(new Change(path + "/" + i, "add", null, b.get(i)));
                else if (i >= b.size()) changes.add(new Change(path + "/" + i, "remove", a.get(i), null));
                else diff(path + "/" + i, a.get(i), b.get(i), changes);
            }
        } else changes.add(new Change(path, "replace", before, after));
    }

    static Map<String, Object> object(Map<String, Object> properties, List<String> required) {
        return Map.of("type", "object", "properties", properties, "required", required, "additionalProperties", false);
    }

    private static Map<String, Object> tool(String name, String description, Map<String, Object> schema) {
        return Map.of("name", name, "description", description, "inputSchema", schema,
                "outputSchema", AgentToolTransport.outputSchema(),
                "annotations", Map.of("readOnlyHint", !List.of("save_business", "delete_business").contains(name),
                        "destructiveHint", List.of("save_business", "delete_business").contains(name), "openWorldHint", false));
    }

    public static Map<String, Object> definitionSchema() {
        var text = Map.<String, Object>of("type", "string");
        var role = Map.<String, Object>of("type", "string", "enum", List.of("local", "target"));
        var freeObject = Map.<String, Object>of("type", "object");
        var step = object(Map.of("target", role, "action", text, "with", freeObject, "produces", freeObject,
                "ui", text, "bind", freeObject), List.of("action"));
        var entry = object(Map.of("kind", Map.of("type", "string", "enum", List.of("initialization", "device", "external")),
                "ui", text, "interaction", text, "name", text, "values", freeObject, "valueDescriptions", freeObject), List.of("kind"));
        var flow = object(Map.of("key", text, "entry", entry, "steps", Map.of("type", "array", "items", step)), List.of("key", "steps"));
        var ui = object(Map.of("key", text, "owner", role, "template", text, "fields", freeObject), List.of("key", "owner", "template"));
        return object(Map.of("id", Map.of("type", "string", "minLength", 1, "maxLength", 64),
                "name", Map.of("type", "string", "minLength", 1, "maxLength", 128), "description", text,
                "devices", object(Map.of("local", object(Map.of(), List.of()), "target", object(Map.of(), List.of())), List.of("local")),
                "uis", Map.of("type", "array", "items", ui), "flows", Map.of("type", "array", "items", flow),
                "mirror", Map.of("type", "boolean")), List.of("name", "devices", "uis", "flows"));
    }

    public static class Missing extends IllegalArgumentException {
        public Missing(String message) { super(message); }
    }

    public static class InvalidCandidate extends IllegalArgumentException {
        public final Review review;
        public InvalidCandidate(Review review) {
            super("候选定义校验未通过，请按 validation.problems 修复后重试");
            this.review = review;
        }
    }
}
