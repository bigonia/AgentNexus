package com.zwbd.agentnexus.sdui.v2.display;

import com.zwbd.agentnexus.sdui.resource.catalog.CustomPageLibraryService;
import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.capability.SchemaKind;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Device-scoped editing metadata. A boot snapshot never grants permission to send a page. */
@Service
@RequiredArgsConstructor
public class DevicePageCatalogService {
    private final CapabilityRegistryV2 registry;
    private final CapabilityQueryService capabilities;
    private final V2SectionCatalog nativePages;
    private final CustomPageRuntimeService runtime;
    private final CustomPageLibraryService library;

    public record Field(String name, String type, String label, boolean required, BigDecimal min,
                        BigDecimal max, Integer minBytes, Integer maxBytes, Object defaultValue,
                        List<String> options, String description, List<Field> children) {}
    public record Page(String type, String displayName, String source, String bootState, String error, String state, boolean available, String moduleSha256, String description,
                       List<Field> fields, Map<String, Integer> constraints) {}
    public record Catalog(String deviceId, String uiSchemaHash, boolean online, String observation,
                          String moduleError, List<Page> pages) {}

    public Catalog catalog(String deviceId) {
        if (capabilities.device(deviceId).isEmpty()) throw new IllegalArgumentException("设备不存在或无权访问");
        if (capabilities.online(deviceId)) runtime.refresh(deviceId).join();
        return describe(deviceId);
    }

    /** Internal editing projection; callers enforce device ownership at their own boundary. */
    public Catalog describe(String deviceId) {
        var schema = registry.knownRawSchemaFor(deviceId, SchemaKind.UI).orElse(null);
        boolean online = capabilities.online(deviceId);
        if (schema == null) return new Catalog(deviceId, null, online, "unknown", null, List.of());
        JsonNode ui = schema.json();
        JsonNode status = runtime.current(deviceId);
        var metadata = library.list();
        String moduleHash = status == null ? library.moduleFor(deviceId, schema.hash()) : status.path("boot_sha256").asText();
        Map<String, Page> pages = new LinkedHashMap<>();
        for (JsonNode template : array(ui, "templates")) {
            String type = template.isTextual() ? template.asText() : template.path("type").asText("");
            nativePages.get(type).ifPresent(value -> pages.put(type, new Page(type, value.displayName(),
                    "native", "declared", null, "declared", online && registry.readinessOf(deviceId).allowsBusiness(), null, "", value.displayFields().stream().map(DevicePageCatalogService::nativeField).toList(), value.constraints())));
        }
        for (JsonNode template : array(ui, "custom_sections")) {
            String type = template.path("type").asText("");
            if (!type.startsWith("custom.") || pages.containsKey(type)) continue;
            var presentation = metadata.stream().filter(p -> p.type().equals(type)
                    && p.moduleSha256().equals(moduleHash)).findFirst().orElse(null);
            List<Field> fields = new ArrayList<>();
            for (JsonNode field : array(template, "fields")) {
                String name = field.path("name").asText("");
                String kind = field.path("kind").asText("");
                fields.add(new Field(name, kind, presentation == null ? name : presentation.fieldLabels().getOrDefault(name, name), field.path("required").asBoolean(false),
                        decimal(field, "min"), decimal(field, "max"), null,
                        field.path("max_bytes").canConvertToInt() ? field.path("max_bytes").intValue() : null,
                        null, List.of(), "", List.of()));
            }
            pages.put(type, new Page(type, presentation == null ? template.path("title").asText(type) : presentation.name(), "custom",
                    template.path("state").asText("unknown"), runtime.current(deviceId) == null ? template.path("error").asText("") : runtime.error(deviceId, type),
                    runtime.state(deviceId, type), "ready".equals(runtime.state(deviceId, type)), presentation == null ? null : presentation.moduleSha256(),
                    presentation == null ? "" : presentation.description(), List.copyOf(fields), Map.of()));
        }
        return new Catalog(deviceId, schema.hash(), online, runtime.current(deviceId) != null ? "runtime" : online ? "boot_snapshot" : "cached_snapshot",
                (status == null ? ui : status).path("module_error").asText(""), List.copyOf(pages.values()));
    }

    private static Field nativeField(V2SectionCatalog.Field field) {
        boolean string = "string".equals(field.type());
        return new Field(field.name(), field.type(), field.label(), field.required(),
                string || field.min() == null ? null : BigDecimal.valueOf(field.min()),
                string || field.max() == null ? null : BigDecimal.valueOf(field.max()),
                string ? field.min() : null, string ? field.max() : null, field.defaultValue(),
                field.options() == null ? List.of() : field.options(), field.description(),
                field.children().stream().map(DevicePageCatalogService::nativeField).toList());
    }

    private static BigDecimal decimal(JsonNode node, String name) {
        JsonNode value = node.get(name);
        return value != null && value.isNumber() ? value.decimalValue() : null;
    }

    private static Iterable<JsonNode> array(JsonNode node, String name) {
        JsonNode value = node.get(name);
        return value != null && value.isArray() ? value : List.of();
    }
}
