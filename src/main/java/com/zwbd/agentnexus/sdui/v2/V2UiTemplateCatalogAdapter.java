package com.zwbd.agentnexus.sdui.v2;

import com.zwbd.agentnexus.sdui.v2.display.DevicePageCatalogService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.orchestration.ui.UiTemplateCatalog;
import com.zwbd.agentnexus.sdui.v2.display.V2SectionCatalog;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Projects v2's canonical section template catalog into the orchestration UI metadata port. */
@Component
public class V2UiTemplateCatalogAdapter implements UiTemplateCatalog {

    private final V2SectionCatalog source;
    private final DevicePageCatalogService pages;
    private final CapabilityQueryService capabilities;

    public V2UiTemplateCatalogAdapter(V2SectionCatalog source,
            DevicePageCatalogService pages,
            CapabilityQueryService capabilities) {
        this.source = source;
        this.pages = pages;
        this.capabilities = capabilities;
    }

    @Override
    public Optional<Template> get(String type) {
        return type == null ? Optional.empty() : source.get(type).map(V2UiTemplateCatalogAdapter::map)
                .or(() -> Optional.ofNullable(all().get(type)));
    }

    @Override
    public boolean isValidType(String type) {
        return type != null && (source.isValidType(type) || all().containsKey(type));
    }

    @Override
    public Set<String> allTypes() {
        return all().keySet();
    }

    @Override
    public Map<String, Template> all() {
        Map<String, Template> templates = new LinkedHashMap<>();
        source.all().forEach((key, value) -> templates.put(key, map(value)));
        // This is editing metadata, not a union of device capabilities. Ambiguous definitions
        // stay unavailable until the caller selects a concrete device.
        Set<String> ambiguous = new java.util.HashSet<>();
        for (var device : capabilities.visibleDevices()) {
            for (var page : pages.describe(device.deviceId()).pages()) {
                if (!"custom".equals(page.source())) continue;
                Template candidate = map(page);
                Template previous = templates.putIfAbsent(page.type(), candidate);
                if (previous != null && !previous.equals(candidate)) ambiguous.add(page.type());
            }
        }
        ambiguous.forEach(templates::remove);
        return Collections.unmodifiableMap(templates);
    }

    @Override
    public Map<String, Template> forDevice(String deviceId) {
        if (capabilities.device(deviceId).isEmpty()) throw new IllegalArgumentException("设备不存在或无权访问");
        Map<String, Template> result = new LinkedHashMap<>();
        for (var page : pages.describe(deviceId).pages()) {
            if ("native".equals(page.source())) source.get(page.type()).ifPresent(t -> result.put(page.type(), map(t)));
            else result.put(page.type(), map(page));
        }
        return Collections.unmodifiableMap(result);
    }

    private static Template map(DevicePageCatalogService.Page page) {
        return new Template(page.type(), page.displayName(), false, page.fields().stream().map(f ->
                new Field(f.name(), f.type(), f.label(), null,
                        "string".equals(f.type()) ? f.minBytes() : f.min(),
                        "string".equals(f.type()) ? f.maxBytes() : f.max(),
                        f.options(), f.description(), f.required(), true, java.util.List.of())).toList(), page.constraints());
    }

    private static Template map(V2SectionCatalog.Template template) {
        return new Template(template.type(), template.displayName(), template.interactive(),
                template.displayFields().stream().map(V2UiTemplateCatalogAdapter::map).toList(),
                template.constraints());
    }

    private static Field map(V2SectionCatalog.Field field) {
        return new Field(field.name(), field.type(), field.label(), field.defaultValue(), field.min(), field.max(),
                field.options(), field.description(), field.required(), field.parameterizable(),
                field.children().stream().map(V2UiTemplateCatalogAdapter::map).toList());
    }
}
