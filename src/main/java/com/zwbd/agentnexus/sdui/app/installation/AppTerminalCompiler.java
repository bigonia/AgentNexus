package com.zwbd.agentnexus.sdui.app.installation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.v2.business.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** Compiles frozen app entries directly to the terminal protocol, without a legacy workflow. */
@Component
@RequiredArgsConstructor
public class AppTerminalCompiler {
    private final ObjectMapper mapper;

    public record Projection(BusinessConfig config, Map<String, Object> routes) { }

    public static String pageId(String installation, String view) {
        return "a_" + UUID.nameUUIDFromBytes((installation + ":" + view).getBytes(StandardCharsets.UTF_8))
                .toString().replace("-", "");
    }

    public static String sceneId(String installation, String view) {
        return pageId(installation, view).substring(0, 30);
    }

    public Projection compile(String installation, String device, String role, JsonNode definition) {
        Map<String, List<TriggerBinding>> bindings = new LinkedHashMap<>();
        Map<String, Object> routes = new LinkedHashMap<>();
        definition.path("entries").fields().forEachRemaining(item -> {
            JsonNode entry = item.getValue();
            String kind = entry.path("type").asText(), view = entry.path("view").asText();
            if (!Set.of("button", "menu").contains(kind)
                    || !role.equals(definition.path("views").path(view).path("role").asText())) return;
            String selector = kind.equals("button") ? entry.path("event").asText() : "menu.select." + menuKey(item.getKey());
            List<ResponseStep> local = new ArrayList<>();
            JsonNode steps = definition.path("operations").path(entry.path("operation").asText()).path("steps");
            // Only a strict fixed page prefix is sunk. No step after a platform boundary is moved.
            for (JsonNode step : steps) {
                JsonNode target = definition.path("views").path(step.path("with").path("pageId").asText());
                if (!step.path("type").asText().equals("call") || !step.path("call").asText().equals("page.open")
                        || step.path("with").has("fields") || !role.equals(target.path("role").asText())
                        || !nativePage(target) || local.size() >= ResponseStep.MAX_PER_BINDING - 1) break;
                local.add(ResponseStep.page(pageId(installation, step.path("with").path("pageId").asText())));
            }
            if (local.size() < steps.size()) {
                String token = "app_" + UUID.randomUUID().toString().replace("-", "");
                routes.put(token, Map.of("entry", item.getKey(), "offset", local.size()));
                local.add(ResponseStep.of("business.interaction", Map.of("token", token)));
            }
            // An empty operation still receives a platform run and an observable result.
            if (local.isEmpty()) {
                String token = "app_" + UUID.randomUUID().toString().replace("-", "");
                routes.put(token, Map.of("entry", item.getKey(), "offset", 0));
                local.add(ResponseStep.of("business.interaction", Map.of("token", token)));
            }
            bindings.computeIfAbsent(view, ignored -> new ArrayList<>()).add(new TriggerBinding(selector,
                    kind.equals("menu") ? TriggerSource.MENU : TriggerSource.PHYSICAL, null, local));
        });
        List<BusinessPage> pages = new ArrayList<>();
        definition.path("views").fields().forEachRemaining(item -> {
            JsonNode view = item.getValue();
            if (!role.equals(view.path("role").asText()) || !nativePage(view)) return;
            Map<String, Object> body = body(definition, item.getKey());
            String id = pageId(installation, item.getKey());
            String parent = view.has("backPageId") ? pageId(installation, view.path("backPageId").asText()) : null;
            BusinessPage page = LocalPageLayout.declare(id, bindings.containsKey(item.getKey()) ? sceneId(installation, item.getKey()) : null, parent, body);
            pages.add(new BusinessPage(page.pageId(), page.sceneId(), page.backPageId(), page.body(), page.values(), id));
        });
        List<BusinessScene> scenes = bindings.entrySet().stream()
                .map(item -> new BusinessScene(sceneId(installation, item.getKey()), item.getKey(), item.getValue())).toList();
        return new Projection(new BusinessConfig(device, 0, scenes, pages, pages.isEmpty() ? null : pages.get(0).pageId()), routes);
    }

    public boolean nativePage(JsonNode view) {
        return Set.of("text_section", "metrics_section", "menu_section", "status_section").contains(view.path("sectionType").asText());
    }

    public Map<String, Object> body(JsonNode definition, String viewId) {
        JsonNode view = definition.path("views").path(viewId);
        Map<String, Object> body = mapper.convertValue(view.path("fields"), Map.class);
        body.put("type", view.path("sectionType").asText());
        if (view.path("sectionType").asText().equals("menu_section")) {
            List<Map<String, Object>> items = new ArrayList<>();
            for (JsonNode item : view.path("fields").path("items")) {
                String[] entryId = {null};
                definition.path("entries").fields().forEachRemaining(e -> {
                    if (e.getValue().path("type").asText().equals("menu") && e.getValue().path("view").asText().equals(viewId)
                            && e.getValue().path("value").equals(item.path("value"))) entryId[0] = e.getKey();
                });
                if (entryId[0] == null) throw new IllegalArgumentException("菜单项缺少入口: " + viewId);
                items.add(Map.of("label", item.path("label").asText(), "token", "local:" + menuKey(entryId[0])));
            }
            body.put("items", items);
        }
        LocalPageLayout.validate(body);
        return body;
    }

    private static String menuKey(String entry) {
        return UUID.nameUUIDFromBytes(entry.getBytes(StandardCharsets.UTF_8)).toString().replace("-", "");
    }
}
