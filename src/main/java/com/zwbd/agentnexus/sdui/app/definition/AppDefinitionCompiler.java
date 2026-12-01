package com.zwbd.agentnexus.sdui.app.definition;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.orchestration.ui.UiTemplateCatalog;
import com.zwbd.agentnexus.sdui.workflow.WorkflowProcessingStore;
import com.zwbd.agentnexus.sdui.workflow.WorkflowV2Actions;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.zwbd.agentnexus.sdui.app.definition.AppSchema.*;

/** New authoring model. Produces draft plans, never dispatches terminal commands. */
@Service
@RequiredArgsConstructor
public class AppDefinitionCompiler {
    private final ObjectMapper mapper;
    private final AppSchema schemas;
    private final WorkflowV2Actions actions;
    private final WorkflowProcessingStore processing;
    private final UiTemplateCatalog templates;
    public static final int MAX_STEPS = 64;
    private static final Set<String> NATIVE_PAGES = Set.of("text_section", "metrics_section", "menu_section", "status_section");
    private static final Set<String> EXCLUDED_ACTIONS = Set.of("display.return_list", "display.section", "display.text");

    public record Problem(String code, String path, String message, String expected, String suggestion) { }
    public record LocalPrefix(String entry, String role, List<String> stepIds, String boundary, String reason) { }
    public record Review(boolean ok, List<Problem> problems, List<LocalPrefix> executionPlans,
                         List<Map<String, Object>> dependencies, List<String> warnings, String phase) { }

    private static final class Context {
        final JsonNode definition;
        final List<Map<String, Object>> dependencies = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();
        int steps;
        Context(JsonNode definition) { this.definition = definition; }
    }

    public Review review(JsonNode definition) {
        var context = new Context(definition);
        try {
            validate(context);
            return new Review(true, List.of(), plans(context), List.copyOf(context.dependencies),
                    List.copyOf(context.warnings), "draft");
        } catch (Invalid e) {
            return new Review(false, List.of(new Problem("invalid_definition", e.path(), e.getMessage(), e.expected(),
                    "按定位字段修正后重新 app_review；草稿校验不代表安装或终端执行成功")), List.of(), List.of(), List.of(), "draft");
        }
    }

    public JsonNode requireValid(JsonNode definition) {
        var context = new Context(definition);
        validate(context);
        return definition;
    }

    public Map<String, Object> actionCatalogue() {
        var catalogue = new LinkedHashMap<String, Object>();
        actions.catalogue().forEach((name, spec) -> { if (!EXCLUDED_ACTIONS.contains(name)) catalogue.put(name, spec); });
        catalogue.put("page.open", Map.of("inputSchema", Map.of("type", "object", "properties", Map.of(
                "pageId", Map.of("type", "string"), "fields", Map.of("type", "object")), "required", List.of("pageId"), "additionalProperties", false),
                "outputs", Map.of(), "deviceRequired", false, "confirmation", "page_rendered_with_rules",
                "note", "角色取自 views[pageId].role；字段覆盖默认值；Lua 沿用 sectionType=custom.* 的现有契约"));
        return catalogue;
    }

    private void validate(Context c) {
        JsonNode d = c.definition;
        check(d.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 262144, "", "定义最多256 KiB");
        fields(d, "", Set.of("schemaVersion", "name", "description", "roles", "views", "operations", "entries", "stateSchema", "initialState"),
                "schemaVersion", "name", "roles", "operations", "entries");
        check(d.path("schemaVersion").isIntegralNumber() && d.path("schemaVersion").canConvertToInt() && d.path("schemaVersion").asInt() == 1, "/schemaVersion", "必须为1");
        text(d.path("name"), "/name", 120);
        if (d.has("description")) check(d.get("description").isTextual() && d.get("description").asText().length() <= 2000, "/description", "必须为最长2000字符的字符串");
        objects(d.path("roles"), "/roles", 0, 8);
        d.path("roles").fields().forEachRemaining(e -> {
            fields(e.getValue(), "/roles/" + e.getKey(), Set.of("description"));
            if (e.getValue().has("description")) text(e.getValue().get("description"), "/roles/" + e.getKey() + "/description", 300);
        });
        if (d.has("stateSchema")) {
            objectSchema(d.get("stateSchema"), "/stateSchema");
            check(d.has("initialState"), "/initialState", "声明状态时必须提供完整初始值");
            schemas.value(d.get("initialState"), d.get("stateSchema"), Map.of(), "/initialState", false);
        } else check(!d.has("initialState"), "/initialState", "先声明 stateSchema");
        if (d.has("views")) {
            objects(d.get("views"), "/views", 0, 16);
            d.get("views").fields().forEachRemaining(e -> view(c, e.getKey(), e.getValue()));
        }
        objects(d.path("operations"), "/operations", 1, 32);
        // Validate all signatures before bodies so forward operation calls are well-defined.
        d.path("operations").fields().forEachRemaining(e -> {
            String p = "/operations/" + e.getKey(); JsonNode op = e.getValue();
            fields(op, p, Set.of("inputSchema", "outputSchema", "steps", "return"), "steps");
            if (op.has("inputSchema")) objectSchema(op.get("inputSchema"), p + "/inputSchema");
            if (op.has("outputSchema")) objectSchema(op.get("outputSchema"), p + "/outputSchema");
            check(op.path("steps").isArray() && !op.path("steps").isEmpty(), p + "/steps", "必须为非空步骤数组");
        });
        d.path("operations").fieldNames().forEachRemaining(name -> operation(c, name));
        var depths = new LinkedHashMap<String, Integer>();
        d.path("operations").fieldNames().forEachRemaining(name -> acyclic(c, name, new HashSet<>(), depths));
        d.path("operations").fieldNames().forEachRemaining(name -> check(expandedSteps(c, d.path("operations").path(name).path("steps"), 0) <= MAX_STEPS,
                "/operations/" + name + "/steps", "操作调用展开后最多64步"));
        objects(d.path("entries"), "/entries", 1, 64);
        var triggers = new HashSet<String>();
        d.path("entries").fields().forEachRemaining(e -> entry(c, e.getKey(), e.getValue(), triggers));
        d.path("views").fields().forEachRemaining(e -> {
            if (e.getValue().path("sectionType").asText().equals("menu_section")) for (var item : e.getValue().path("fields").path("items"))
                check(triggers.contains("menu:" + e.getKey() + ":" + item.path("value").asText()), "/views/" + e.getKey() + "/fields/items", "每个菜单选项必须配置对应 menu 入口");
        });
        c.warnings.add("执行计划仅为逻辑分析：未检查真实设备绑定、终端缓存页面协议、资源副本和 Lua 模块可用性，不可直接下发");
    }

    private void view(Context c, String name, JsonNode view) {
        String p = "/views/" + name;
        fields(view, p, Set.of("role", "sectionType", "fields", "backPageId"), "role", "sectionType", "fields");
        role(c, view.path("role"), p + "/role");
        if (view.has("backPageId")) {
            String parentId = view.path("backPageId").asText();
            var parent = c.definition.path("views").path(parentId);
            check(!name.equals(parentId) && parent.isObject(), p + "/backPageId", "引用同角色的其他已声明原生页面");
            check(parent.path("role").equals(view.path("role")) && NATIVE_PAGES.contains(parent.path("sectionType").asText())
                    && !parent.path("sectionType").asText().equals("status_section"), p + "/backPageId", "上一级必须为同角色的非状态原生页面");
            Set<String> visited = new HashSet<>(); visited.add(name);
            String cursor = parentId;
            while (cursor != null) {
                check(visited.add(cursor), p + "/backPageId", "返回关系不能成环");
                var candidate = c.definition.path("views").path(cursor);
                cursor = candidate.has("backPageId") ? candidate.path("backPageId").asText() : null;
            }
            check(NATIVE_PAGES.contains(view.path("sectionType").asText()) && !view.path("sectionType").asText().equals("status_section"), p + "/backPageId", "仅非状态原生页面声明返回目标");
        }
        String type = view.path("sectionType").asText();
        check(NATIVE_PAGES.contains(type) || type.matches("custom\\.[A-Za-z][A-Za-z0-9_]{0,55}"), p + "/sectionType", "使用 text_section、metrics_section、menu_section、status_section 或已有 custom.* Lua 类型");
        check(view.path("fields").isObject(), p + "/fields", "默认字段必须为对象");
        check(!binding(view.path("fields")), p + "/fields", "默认页面字段只能是固定值，动态字段在 page.open 中提供");
        if (type.equals("menu_section")) {
            JsonNode items = view.path("fields").path("items");
            check(items.isArray() && !items.isEmpty() && items.size() <= 5, p + "/fields/items", "菜单包含1至5个选项");
            var seen = new HashSet<String>();
            for (int i = 0; i < items.size(); i++) {
                var item = items.get(i); String ip = p + "/fields/items/" + i;
                fields(item, ip, Set.of("label", "value"), "label", "value");
                text(item.path("label"), ip + "/label", 48);
                check(item.path("label").asText().getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 48, ip + "/label", "标签最多48 UTF-8字节");
                text(item.path("value"), ip + "/value", 128);
                check(seen.add(item.path("value").asText()), ip + "/value", "菜单值不可重复");
            }
        }
        c.dependencies.add(Map.of("kind", type.startsWith("custom.") ? "lua_section" : "page", "pageId", name, "role", view.path("role").asText(), "sectionType", type));
        if (type.startsWith("custom.")) c.warnings.add(p + ": Lua 模块仍由 page_* 部署；安装时按目标设备真实字段契约检查，不引入 moduleId/revision 新语法");
        else schemas.value(view.path("fields"), pageSchema(type, false), Map.of(), p + "/fields", false);
    }

    private void operation(Context c, String name) {
        var op = c.definition.path("operations").path(name);
        String path = "/operations/" + name;
        var refs = new LinkedHashMap<String, JsonNode>();
        schemas.references(refs, "input", op.has("inputSchema") ? op.get("inputSchema") : schemas.object());
        if (c.definition.has("stateSchema")) schemas.references(refs, "state", c.definition.get("stateSchema"));
        // Event data must be mapped by an entry into operation input, never ambient operation state.
        steps(c, op.path("steps"), path + "/steps", refs, new HashSet<>(), 0);
        JsonNode output = op.has("outputSchema") ? op.get("outputSchema") : schemas.object();
        schemas.value(op.has("return") ? op.get("return") : mapper.createObjectNode(), output, refs, path + "/return", true);
    }

    private void steps(Context c, JsonNode steps, String p, Map<String, JsonNode> refs, Set<String> ids, int depth) {
        check(depth <= 4, p, "条件最多嵌套4层");
        check(steps.isArray(), p, "必须为步骤数组");
        for (int i = 0; i < steps.size(); i++) {
            JsonNode step = steps.get(i); String sp = p + "/" + i;
            check(++c.steps <= MAX_STEPS, sp, "整份定义最多64个步骤");
            check(step.isObject(), sp, "必须为对象");
            String id = step.path("id").asText(); identifier(id, sp + "/id");
            check(ids.add(id), sp + "/id", "同一操作内步骤 ID 不可重复，包括不同分支");
            String kind = step.path("type").asText();
            JsonNode output;
            switch (kind) {
                case "call" -> {
                    fields(step, sp, Set.of("id", "type", "call", "role", "with"), "id", "type", "call", "with");
                    check(step.path("with").isObject(), sp + "/with", "必须为对象");
                    String call = step.path("call").asText();
                    if (call.startsWith("operation.")) {
                        check(!step.has("role"), sp + "/role", "操作调用不指定设备角色");
                        var target = c.definition.path("operations").get(call.substring(10));
                        check(target != null, sp + "/call", "引用已声明操作 operation.<名称>");
                        schemas.value(step.get("with"), target.has("inputSchema") ? target.get("inputSchema") : schemas.object(), refs, sp + "/with", true);
                        output = target.has("outputSchema") ? target.get("outputSchema") : schemas.object();
                    } else if (call.equals("page.open")) {
                        check(!step.has("role"), sp + "/role", "页面角色取自 views 中的定义");
                        fields(step.get("with"), sp + "/with", Set.of("pageId", "fields"), "pageId");
                        String page = step.path("with").path("pageId").asText();
                        check(step.path("with").path("pageId").isTextual() && c.definition.path("views").has(page), sp + "/with/pageId", "引用固定的已声明页面 ID");
                        var overrides = step.path("with").path("fields");
                        if (!overrides.isMissingNode()) {
                            check(overrides.isObject(), sp + "/with/fields", "必须为字段对象");
                            inspectReferences(overrides, refs, sp + "/with/fields");
                        }
                        String sectionType = c.definition.path("views").path(page).path("sectionType").asText();
                        if (sectionType.equals("menu_section")) check(!overrides.has("items"), sp + "/with/fields/items", "菜单选项由安装定义固定，不能在运行时改变入口映射");
                        if (!sectionType.startsWith("custom.")) {
                            var values = (com.fasterxml.jackson.databind.node.ObjectNode) c.definition.path("views").path(page).path("fields").deepCopy();
                            if (overrides.isObject()) overrides.fields().forEachRemaining(e -> values.set(e.getKey(), e.getValue()));
                            schemas.value(values, pageSchema(sectionType, true), refs, sp + "/with/fields", true);
                        }
                        output = schemas.object();
                    } else {
                        var spec = actions.specs().get(call);
                        check(spec != null && !EXCLUDED_ACTIONS.contains(call), sp + "/call", "使用 app_contract 返回的原子动作或 page.open");
                        if (spec.device()) role(c, step.path("role"), sp + "/role");
                        else check(!step.has("role"), sp + "/role", "平台动作不指定设备角色");
                        schemas.value(step.get("with"), mapper.valueToTree(spec.parameters()), refs, sp + "/with", true);
                        output = output(spec.outputs());
                        if (step.path("with").has("resourceId")) {
                            var resource = step.path("with").get("resourceId");
                            if (resource.isTextual()) c.dependencies.add(Map.of("kind", "material", "resourceId", resource.asText(), "path", sp + "/with/resourceId"));
                        }
                        if (step.path("with").has("creationId")) {
                            check(step.path("with").get("creationId").isTextual(), sp + "/with/creationId", "作品必须引用固定不可变 creationId");
                            c.dependencies.add(Map.of("kind", "creation", "creationId", step.path("with").path("creationId").asText(), "path", sp + "/with/creationId"));
                        }
                    }
                    schemas.references(refs, "steps." + id, output);
                }
                case "if" -> {
                    fields(step, sp, Set.of("id", "type", "condition", "then", "else"), "id", "type", "condition", "then", "else");
                    condition(step.get("condition"), refs, sp + "/condition");
                    steps(c, step.get("then"), sp + "/then", new LinkedHashMap<>(refs), ids, depth + 1);
                    steps(c, step.get("else"), sp + "/else", new LinkedHashMap<>(refs), ids, depth + 1);
                }
                case "process" -> {
                    fields(step, sp, Set.of("id", "type", "processorId", "processorRevision", "timeoutSeconds", "with"), "id", "type", "processorId", "processorRevision", "timeoutSeconds", "with");
                    text(step.path("processorId"), sp + "/processorId", 128);
                    check(step.path("processorRevision").isIntegralNumber() && step.path("processorRevision").canConvertToInt() && step.path("processorRevision").asInt() > 0, sp + "/processorRevision", "必须为正修订");
                    check(step.path("timeoutSeconds").isIntegralNumber() && step.path("timeoutSeconds").canConvertToInt() && step.path("timeoutSeconds").asInt() >= 1 && step.path("timeoutSeconds").asInt() <= 3600, sp + "/timeoutSeconds", "必须为1至3600秒");
                    WorkflowProcessingStore.Processor processor;
                    try { processor = processing.processor(step.path("processorId").asText(), step.path("processorRevision").asInt()); }
                    catch (com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure e) { throw new Invalid(sp + "/processorId", "引用当前用户的有效处理器修订"); }
                    check(processor.enabled(), sp + "/processorId", "处理器必须已启用");
                    schemas.value(step.path("with"), processor.inputSchema(), refs, sp + "/with", true);
                    schemas.references(refs, "steps." + id, processor.outputSchema());
                    c.dependencies.add(Map.of("kind", "processor", "processorId", processor.id(), "revision", processor.revision()));
                }
                case "state.set" -> {
                    fields(step, sp, Set.of("id", "type", "key", "value"), "id", "type", "key", "value");
                    String key = step.path("key").asText();
                    var target = c.definition.path("stateSchema").path("properties").get(key);
                    check(target != null, sp + "/key", "引用 stateSchema 中的顶层字段");
                    schemas.value(step.get("value"), target, refs, sp + "/value", true);
                    schemas.references(refs, "state." + key, target);
                }
                default -> throw new Invalid(sp + "/type", "步骤类型为 call、if、process 或 state.set");
            }
        }
    }

    private void entry(Context c, String name, JsonNode entry, Set<String> triggers) {
        String p = "/entries/" + name;
        fields(entry, p, Set.of("type", "view", "event", "value", "operation", "with"), "type", "operation", "with");
        String type = entry.path("type").asText();
        check(Set.of("button", "menu", "external", "open").contains(type), p + "/type", "入口类型为 button、menu、external 或 open");
        var operation = c.definition.path("operations").get(entry.path("operation").asText());
        check(operation != null, p + "/operation", "引用已声明的操作");
        var refs = new LinkedHashMap<String, JsonNode>();
        if (type.equals("external")) {
            check(!entry.has("view") && !entry.has("event") && !entry.has("value"), p, "external 仅指定操作和输入映射");
            schemas.references(refs, "input", operation.has("inputSchema") ? operation.get("inputSchema") : schemas.object());
        } else {
            check(!entry.has("value") || type.equals("menu"), p + "/value", "value 只用于菜单选项");
            check(!entry.has("event") || type.equals("button"), p + "/event", "event 只用于按钮");
            String page = entry.path("view").asText();
            var view = c.definition.path("views").get(page);
            if (!type.equals("open")) check(view != null, p + "/view", "按钮和菜单必须绑定已声明页面");
            else check(!entry.has("view") || view != null, p + "/view", "引用已声明页面");
            String selector = "";
            if (type.equals("button")) {
                text(entry.path("event"), p + "/event", 100);
                check(entry.path("event").asText().matches("button\\.(plus|pwr|boot)\\.(down|up|short_press|long_press)"), p + "/event", "使用实际按钮原始事件；安装时再检查设备可配置性");
                if (view.path("sectionType").asText().equals("menu_section")) check(!Set.of("button.plus.short_press", "button.pwr.short_press").contains(entry.path("event").asText()), p + "/event", "不能覆盖原生菜单导航／确认键");
                selector = entry.path("event").asText();
                refs.put("event.name", schemas.type("string")); refs.put("event.deviceId", schemas.type("string"));
            } else if (type.equals("menu")) {
                check(view.path("sectionType").asText().equals("menu_section"), p + "/view", "菜单入口必须绑定 menu_section");
                text(entry.path("value"), p + "/value", 128);
                boolean found = false;
                for (var item : view.path("fields").path("items")) if (item.path("value").equals(entry.path("value"))) found = true;
                check(found, p + "/value", "引用菜单中已定义的选项值");
                selector = entry.path("value").asText();
                refs.put("event.value", schemas.type("string")); refs.put("event.deviceId", schemas.type("string"));
            }
            check(triggers.add(type + ":" + (type.equals("open") ? "" : page) + ":" + selector), p, "同一页面触发不可重复；业务仅一个 open 入口");
        }
        schemas.value(entry.get("with"), operation.has("inputSchema") ? operation.get("inputSchema") : schemas.object(), refs, p + "/with", true);
    }

    private void condition(JsonNode condition, Map<String, JsonNode> refs, String path) {
        fields(condition, path, Set.of("left", "op", "right"), "left", "op", "right");
        String op = condition.path("op").asText();
        check(Set.of("eq", "ne", "gt", "gte", "lt", "lte").contains(op), path + "/op", "必须为明确比较符");
        var left = inferred(condition.get("left"), refs, path + "/left");
        var right = inferred(condition.get("right"), refs, path + "/right");
        boolean numeric = Set.of("integer", "number").contains(left.path("type").asText()) && Set.of("integer", "number").contains(right.path("type").asText());
        check(numeric || left.path("type").equals(right.path("type")), path, "比较值类型必须相同或均为数字");
        check(op.equals("eq") || op.equals("ne") || numeric, path, "大小比较只接受数字");
    }

    private JsonNode inferred(JsonNode value, Map<String, JsonNode> refs, String p) {
        if (value.isObject() && value.has("ref")) return schemas.reference(value, refs, p);
        if (value.isObject() && value.has("literal")) { check(value.size() == 1, p, "literal 只允许一个字段"); value = value.get("literal"); }
        check(!value.isNull(), p, "不支持 null 比较");
        return schemas.type(value.isTextual() ? "string" : value.isIntegralNumber() ? "integer" : value.isNumber() ? "number" : value.isBoolean() ? "boolean" : value.isArray() ? "array" : "object");
    }

    private void inspectReferences(JsonNode value, Map<String, JsonNode> refs, String p) {
        if (value.isObject() && value.has("ref")) { schemas.reference(value, refs, p); return; }
        if (value.isObject() && value.has("literal")) { check(value.size() == 1, p, "literal 只允许一个字段"); return; }
        if (value.isObject()) value.fields().forEachRemaining(e -> inspectReferences(e.getValue(), refs, p + "/" + pointer(e.getKey())));
        else if (value.isArray()) for (int i = 0; i < value.size(); i++) inspectReferences(value.get(i), refs, p + "/" + i);
    }

    private JsonNode output(Map<String, String> outputs) {
        var node = mapper.createObjectNode().put("type", "object");
        var properties = node.putObject("properties"); var required = node.putArray("required");
        outputs.forEach((name, type) -> { properties.set(name, schemas.type(type)); required.add(name); });
        node.put("additionalProperties", false);
        return node;
    }

    private int acyclic(Context c, String name, Set<String> stack, Map<String, Integer> depths) {
        check(stack.add(name), "/operations/" + name, "禁止递归调用操作");
        if (depths.containsKey(name)) { stack.remove(name); return depths.get(name); }
        int longest = 0;
        for (var call : calls(c.definition.path("operations").path(name).path("steps"))) longest = Math.max(longest, 1 + acyclic(c, call, stack, depths));
        stack.remove(name);
        check(longest <= 8, "/operations/" + name, "操作调用深度最多8层");
        depths.put(name, longest);
        return longest;
    }

    private List<String> calls(JsonNode steps) {
        var result = new ArrayList<String>();
        for (var step : steps) {
            if (step.path("type").asText().equals("call") && step.path("call").asText().startsWith("operation.")) result.add(step.path("call").asText().substring(10));
            if (step.path("type").asText().equals("if")) { result.addAll(calls(step.path("then"))); result.addAll(calls(step.path("else"))); }
        }
        return result;
    }

    private int expandedSteps(Context c, JsonNode steps, int depth) {
        check(depth <= 16, "/operations", "展开深度超限");
        int count = 0;
        for (var step : steps) {
            count++;
            if (step.path("call").asText().startsWith("operation.")) count += expandedSteps(c, c.definition.path("operations").path(step.path("call").asText().substring(10)).path("steps"), depth + 1);
            if (step.path("type").asText().equals("if")) count += expandedSteps(c, step.path("then"), depth + 1) + expandedSteps(c, step.path("else"), depth + 1);
            if (count > MAX_STEPS) return count;
        }
        return count;
    }

    private List<LocalPrefix> plans(Context c) {
        var result = new ArrayList<LocalPrefix>();
        c.definition.path("entries").fields().forEachRemaining(e -> {
            JsonNode entry = e.getValue(); String type = entry.path("type").asText();
            String source = c.definition.path("views").path(entry.path("view").asText()).path("role").asText();
            var prefix = new ArrayList<String>(); String boundary = ""; String reason = "固定本机前缀候选；仍需真实设备能力、资源与安装检查";
            if (type.equals("external") || type.equals("open")) reason = "平台入口，由平台执行整条操作";
            else {
                for (var step : c.definition.path("operations").path(entry.path("operation").asText()).path("steps")) {
                    String current = boundaryReason(c, step, source);
                    if (current != null) { boundary = step.path("id").asText(); reason = current; break; }
                    prefix.add(step.path("id").asText());
                }
            }
            result.add(new LocalPrefix(e.getKey(), source, List.copyOf(prefix), boundary, reason));
        });
        return result;
    }

    private String boundaryReason(Context c, JsonNode step, String role) {
        if (!step.path("type").asText().equals("call")) return "条件、处理器或实例状态由平台执行，之后不再下沉";
        String call = step.path("call").asText();
        if (call.startsWith("operation.")) return "具名操作调用暂保留平台执行，后续统一展开后再判定下沉";
        if (binding(step.path("with"))) return "参数依赖运行数据，由平台求值，之后不再下沉";
        String target = call.equals("page.open") ? c.definition.path("views").path(step.path("with").path("pageId").asText()).path("role").asText() : step.path("role").asText();
        if (target.isBlank()) return "平台原子能力，之后不再下沉";
        if (!role.equals(target)) return "跨设备动作形成顺序边界，之后不再下沉";
        if (!Set.of("page.open", "light.set", "light.off", "device.volume", "device.brightness", "audio.material", "audio.stop", "image.material").contains(call)) return "该能力尚未提供本地下沉契约，之后由平台执行";
        return null;
    }

    private boolean binding(JsonNode value) {
        if (value.isObject() && value.has("literal")) return false;
        if (value.isObject() && value.has("ref")) return true;
        for (var child : value) if (binding(child)) return true;
        return false;
    }

    private JsonNode pageSchema(String type, boolean required) {
        var template = templates.get(type).orElseThrow(() -> new Invalid("/views", "原生模板目录缺少 " + type));
        var schema = fieldSchema(template.displayFields(), required, type.equals("menu_section"));
        var items = schema.path("properties").path("items");
        if (items.isObject()) {
            ((com.fasterxml.jackson.databind.node.ObjectNode) items).put("minItems", 1);
            ((com.fasterxml.jackson.databind.node.ObjectNode) items).put("maxItems", type.equals("menu_section") ? 5 : 4);
        }
        return schema;
    }

    private com.fasterxml.jackson.databind.node.ObjectNode fieldSchema(List<UiTemplateCatalog.Field> fields, boolean required, boolean menu) {
        var schema = mapper.createObjectNode().put("type", "object").put("additionalProperties", false);
        var properties = schema.putObject("properties"); var keys = schema.putArray("required");
        for (var field : fields) {
            String name = menu && field.name().equals("token") ? "value" : field.name();
            String type = field.type().equals("enum") ? "string" : field.type();
            var value = properties.putObject(name).put("type", type);
            if (required && field.required()) keys.add(name);
            if (type.equals("array")) value.set("items", fieldSchema(field.children() == null ? List.of() : field.children(), true, menu));
            if (field.min() != null) value.put(type.equals("string") ? "minLength" : "minimum", field.min().intValue());
            if (field.max() != null) value.put(type.equals("string") ? "maxLength" : "maximum", menu && name.equals("value") ? 128 : field.max().intValue());
            if (type.equals("string") && field.max() != null) value.put("x-maxBytes", menu && name.equals("value") ? 512 : field.max().intValue());
            if (field.options() != null && !field.options().isEmpty()) value.set("enum", mapper.valueToTree(field.options()));
        }
        return schema;
    }

    private void objectSchema(JsonNode value, String path) { schemas.validate(value, path); check(value.path("type").asText().equals("object"), path, "必须为 object Schema"); }
    private static void text(JsonNode value, String path, int max) { check(value.isTextual() && !value.asText().isBlank() && value.asText().length() <= max, path, "必须为非空字符串，最长" + max + "字符"); }
    private static void objects(JsonNode value, String p, int min, int max) {
        check(value.isObject() && value.size() >= min && value.size() <= max, p, "必须为包含" + min + "至" + max + "项的对象");
        value.fieldNames().forEachRemaining(key -> identifier(key, p + "/" + pointer(key)));
    }
    private static void role(Context c, JsonNode value, String p) { check(value.isTextual() && c.definition.path("roles").has(value.asText()), p, "引用 roles 声明的逻辑设备角色，不使用设备 ID"); }
}
