package com.zwbd.agentnexus.sdui.app.definition;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Bounded JSON contracts shared by authoring and subsequent execution. No expression evaluation. */
@Component
public class AppSchema {
    private final ObjectMapper mapper;
    private static final Set<String> TYPES = Set.of("object", "array", "string", "integer", "number", "boolean");
    private static final Set<String> KEYWORDS = Set.of("type", "properties", "required", "additionalProperties", "items",
            "enum", "minimum", "maximum", "minLength", "maxLength", "minItems", "maxItems", "description", "x-workflowType", "x-maxBytes");

    public AppSchema(ObjectMapper mapper) { this.mapper = mapper; }

    public static final class Invalid extends IllegalArgumentException {
        private final String path;
        private final String expected;
        public Invalid(String path, String expected) {
            super(path + ": " + expected);
            this.path = path;
            this.expected = expected;
        }
        public String path() { return path; }
        public String expected() { return expected; }
    }

    public static void check(boolean condition, String path, String expected) {
        if (!condition) throw new Invalid(path, expected);
    }

    public static String pointer(String key) { return key.replace("~", "~0").replace("/", "~1"); }

    public static void fields(JsonNode node, String path, Set<String> allowed, String... required) {
        check(node.isObject(), path, "必须为对象");
        node.fieldNames().forEachRemaining(key -> check(allowed.contains(key), path + "/" + pointer(key), "不支持此字段"));
        for (String key : required) check(node.has(key), path + "/" + key, "缺少必填字段");
    }

    public static void identifier(String name, String path) {
        check(name != null && name.matches("[A-Za-z][A-Za-z0-9_]{0,63}"), path, "标识以字母开头，仅含字母数字下划线，最长64字符");
    }

    public void validate(JsonNode schema, String path) { validate(schema, path, 0); }

    private void validate(JsonNode schema, String path, int depth) {
        check(depth <= 8, path, "Schema 嵌套最多8层");
        fields(schema, path, KEYWORDS, "type");
        String type = schema.path("type").asText();
        check(TYPES.contains(type), path + "/type", "必须为受支持的 JSON 类型");
        if (schema.has("description")) check(schema.get("description").isTextual(), path + "/description", "必须为字符串");
        if (schema.has("x-workflowType")) check(type.equals("object") && schema.path("x-workflowType").asText().equals("audio"), path, "仅支持 object 音频产物标记");
        for (String key : List.of("properties", "required", "additionalProperties"))
            if (schema.has(key)) check(type.equals("object"), path + "/" + key, "只适用于 object");
        for (String key : List.of("items", "minItems", "maxItems"))
            if (schema.has(key)) check(type.equals("array"), path + "/" + key, "只适用于 array");
        for (String key : List.of("minLength", "maxLength", "x-maxBytes"))
            if (schema.has(key)) check(type.equals("string"), path + "/" + key, "只适用于 string");
        for (String key : List.of("minimum", "maximum"))
            if (schema.has(key)) check(type.equals("number") || type.equals("integer"), path + "/" + key, "只适用于数字");
        if (schema.has("properties")) {
            check(schema.get("properties").isObject(), path + "/properties", "必须为对象");
            schema.get("properties").fields().forEachRemaining(e -> {
                identifier(e.getKey(), path + "/properties/" + pointer(e.getKey()));
                validate(e.getValue(), path + "/properties/" + pointer(e.getKey()), depth + 1);
            });
        }
        if (schema.has("required")) {
            check(schema.get("required").isArray(), path + "/required", "必须为数组");
            var seen = new HashSet<String>();
            for (var key : schema.get("required")) check(key.isTextual() && schema.path("properties").has(key.asText()) && seen.add(key.asText()), path + "/required", "必填字段必须已声明且不重复");
        }
        if (schema.has("additionalProperties")) check(schema.get("additionalProperties").isBoolean(), path + "/additionalProperties", "必须为布尔值");
        if (type.equals("array")) { check(schema.has("items"), path + "/items", "数组必须声明元素契约"); validate(schema.get("items"), path + "/items", depth + 1); }
        for (String key : List.of("minLength", "maxLength", "minItems", "maxItems", "x-maxBytes"))
            if (schema.has(key)) check(schema.get(key).isIntegralNumber() && schema.get(key).canConvertToInt() && schema.get(key).asInt() >= 0, path + "/" + key, "必须为非负整数");
        for (String key : List.of("minimum", "maximum")) if (schema.has(key)) check(schema.get(key).isNumber(), path + "/" + key, "必须为数字");
        for (var pair : List.of(List.of("minimum", "maximum"), List.of("minLength", "maxLength"), List.of("minItems", "maxItems")))
            if (schema.has(pair.get(0)) && schema.has(pair.get(1))) check(schema.get(pair.get(0)).decimalValue().compareTo(schema.get(pair.get(1)).decimalValue()) <= 0, path, "最小值不能超过最大值");
        if (schema.has("enum")) {
            check(schema.get("enum").isArray() && !schema.get("enum").isEmpty(), path + "/enum", "必须为非空数组");
            var withoutEnum = schema.deepCopy(); ((com.fasterxml.jackson.databind.node.ObjectNode) withoutEnum).remove("enum");
            for (var value : schema.get("enum")) value(value, withoutEnum, Map.of(), path + "/enum", false);
        }
    }

    public JsonNode object() { return mapper.valueToTree(Map.of("type", "object", "properties", Map.of(), "additionalProperties", false)); }
    public JsonNode type(String type) {
        return type.equals("audio") ? mapper.valueToTree(Map.of("type", "object", "x-workflowType", "audio")) : mapper.valueToTree(Map.of("type", type));
    }

    public void references(Map<String, JsonNode> refs, String prefix, JsonNode schema) {
        refs.put(prefix, schema);
        for (var key : schema.path("required")) {
            String name = key.asText();
            references(refs, prefix + "." + name, schema.path("properties").path(name));
        }
    }

    public JsonNode reference(JsonNode value, Map<String, JsonNode> refs, String path) {
        check(value.size() == 1 && value.path("ref").isTextual(), path, "引用格式为单字段 {ref:路径}");
        var source = refs.get(value.path("ref").asText());
        check(source != null, path + "/ref", "引用必填输入、显式状态或当前路径已产生的输出");
        return source;
    }

    public void value(JsonNode value, JsonNode target, Map<String, JsonNode> refs, String path, boolean bindings) {
        value(value, target, refs, path, bindings, 0);
    }

    private void value(JsonNode value, JsonNode target, Map<String, JsonNode> refs, String path, boolean bindings, int depth) {
        check(depth <= 20, path, "值嵌套最多20层");
        if (bindings && value.isObject() && value.has("ref")) {
            compatible(reference(value, refs, path), target, path);
            return;
        }
        if (bindings && value.isObject() && value.has("literal")) {
            check(value.size() == 1, path, "literal 不可混入其他字段");
            value(value.get("literal"), target, refs, path, false, depth + 1);
            return;
        }
        String type = target.path("type").asText();
        boolean valid = switch (type) {
            case "object" -> value.isObject(); case "array" -> value.isArray();
            case "string" -> value.isTextual(); case "integer" -> value.isIntegralNumber();
            case "number" -> value.isNumber(); case "boolean" -> value.isBoolean();
            default -> false;
        };
        check(valid, path, "期望 " + type);
        if (target.has("x-workflowType")) {
            check(value.path("type").asText().equals("audio") && value.path("artifactId").isTextual() && !value.path("artifactId").asText().isBlank(), path, "音频必须为就绪产物引用 {artifactId,type:audio}，归属在执行期校验");
        }
        if (type.equals("object")) {
            for (var required : target.path("required")) check(value.has(required.asText()), path + "/" + pointer(required.asText()), "缺少必填值");
            value.fields().forEachRemaining(e -> {
                var property = target.path("properties").get(e.getKey());
                check(property != null || !target.has("additionalProperties") || target.path("additionalProperties").asBoolean(), path + "/" + pointer(e.getKey()), "不允许未声明字段");
                if (property != null) value(e.getValue(), property, refs, path + "/" + pointer(e.getKey()), bindings, depth + 1);
            });
        } else if (type.equals("array")) {
            bound(value.size(), target, "minItems", "maxItems", path);
            for (int i = 0; i < value.size(); i++) value(value.get(i), target.path("items"), refs, path + "/" + i, bindings, depth + 1);
        } else if (type.equals("string")) {
            bound(value.asText().codePointCount(0, value.asText().length()), target, "minLength", "maxLength", path);
            if (target.has("x-maxBytes")) check(value.asText().getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= target.path("x-maxBytes").asInt(), path, "字符串超过 UTF-8 字节限制");
        }
        else if (value.isNumber()) {
            if (target.has("minimum")) check(value.decimalValue().compareTo(target.get("minimum").decimalValue()) >= 0, path, "数值低于最小值");
            if (target.has("maximum")) check(value.decimalValue().compareTo(target.get("maximum").decimalValue()) <= 0, path, "数值超过最大值");
        }
        if (target.has("enum")) { boolean found = false; for (var allowed : target.get("enum")) if (allowed.equals(value)) found = true; check(found, path, "值不在 enum 中"); }
    }

    private void compatible(JsonNode source, JsonNode target, String path) {
        String from = source.path("type").asText(), to = target.path("type").asText();
        check(from.equals(to) || from.equals("integer") && to.equals("number"), path, "引用类型 " + from + " 不匹配 " + to);
        check(!target.has("x-workflowType") || target.path("x-workflowType").equals(source.path("x-workflowType")), path, "引用必须为音频产物");
        if (to.equals("object")) {
            for (var key : target.path("required")) check(required(source, key.asText()), path, "来源必须保证字段 " + key.asText());
            source.path("properties").fields().forEachRemaining(e -> {
                var next = target.path("properties").get(e.getKey());
                check(next != null || !target.has("additionalProperties") || target.path("additionalProperties").asBoolean(), path, "来源包含不允许的字段 " + e.getKey());
                if (next != null) compatible(e.getValue(), next, path + "/" + pointer(e.getKey()));
            });
        } else if (to.equals("array")) compatible(source.path("items"), target.path("items"), path + "/items");
        // Bounds are rechecked after binding at execution time; draft checking establishes types only.
    }

    private boolean required(JsonNode schema, String name) {
        for (var key : schema.path("required")) if (name.equals(key.asText())) return true;
        return false;
    }

    private static void bound(int value, JsonNode schema, String min, String max, String path) {
        if (schema.has(min)) check(value >= schema.get(min).asInt(), path, "长度低于 " + schema.get(min));
        if (schema.has(max)) check(value <= schema.get(max).asInt(), path, "长度超过 " + schema.get(max));
    }
}
