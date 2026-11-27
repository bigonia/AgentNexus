package com.zwbd.agentnexus.sdui.v2.display;

import java.util.concurrent.CompletableFuture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class CustomPageValidator {
    private final DevicePageCatalogService pages;
    private final CustomPageRuntimeService runtime;
    private final ObjectMapper mapper;

    public boolean custom(String type) { return type != null && type.startsWith("custom."); }

    public DevicePageCatalogService.Page template(String device, String type) {
        return pages.describe(device).pages().stream().filter(p -> p.type().equals(type) && "custom".equals(p.source()))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("设备未声明自定义页面：" + type));
    }

    /** Editor checks literals and reference types; all resolved values are checked again before transport. */
    public void validate(String device, String type, JsonNode fields, Map<String, JsonNode> references) {
        var page = template(device, type);
        if (fields == null || !fields.isObject()) throw new IllegalArgumentException("页面 fields 必须为对象");
        var declarations = new LinkedHashMap<String, DevicePageCatalogService.Field>();
        page.fields().forEach(field -> declarations.put(field.name(), field));
        fields.fieldNames().forEachRemaining(name -> {
            if (!declarations.containsKey(name)) throw new IllegalArgumentException("页面未声明字段：" + name);
        });
        for (var field : page.fields()) {
            JsonNode value = fields.get(field.name());
            if (value == null) {
                if (field.required()) throw new IllegalArgumentException("页面缺少必填字段：" + field.name());
                continue;
            }
            if (references != null && value.isObject() && value.has("ref")) {
                JsonNode source = references.get(value.path("ref").asText());
                if (value.size() != 1 || source == null || !(field.type().equals(source.path("type").asText())
                        || "number".equals(field.type()) && "integer".equals(source.path("type").asText())))
                    throw new IllegalArgumentException("页面字段引用类型不匹配：" + field.name());
                continue;
            }
            if (references != null && value.isObject() && value.size() == 1 && value.has("literal")) value = value.get("literal");
            boolean valid = switch (field.type()) {
                case "string" -> value.isTextual() && (field.maxBytes() == null
                        || value.asText().getBytes(StandardCharsets.UTF_8).length <= field.maxBytes());
                case "boolean" -> value.isBoolean();
                case "integer", "number" -> numeric(value, field);
                default -> false;
            };
            if (!valid) throw new IllegalArgumentException("页面字段类型或范围不合法：" + field.name());
        }
    }

    private boolean numeric(JsonNode value, DevicePageCatalogService.Field field) {
        if (!value.isNumber() || !Double.isFinite(value.doubleValue())) return false;
        BigDecimal number = value.decimalValue();
        return (!"integer".equals(field.type()) || number.stripTrailingZeros().scale() <= 0)
                && (field.min() == null || number.compareTo(field.min()) >= 0)
                && (field.max() == null || number.compareTo(field.max()) <= 0);
    }

    public CompletableFuture<Void> validateForSend(String device, String type, Map<?, ?> fields) {
        validate(device, type, mapper.valueToTree(fields), null);
        return runtime.refresh(device).thenApply(observed -> {
            if (observed == null || !"ready".equals(runtime.state(device, type)))
                throw new IllegalArgumentException("自定义页面不可用：" + runtime.error(device, type));
            return null;
        });
    }

    public void refreshAfterFailure(String device) { runtime.refresh(device).exceptionally(error -> null); }
}
