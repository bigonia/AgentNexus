package com.zwbd.agentnexus.sdui.v2.display;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Explicit parent links between confirmed native pages; never records a history stack. */
@Service
@RequiredArgsConstructor
public class PageNavigationService {
    private static final int MAX_PAGES = 32;
    private static final Set<String> NATIVE = Set.of("text_section", "metrics_section", "menu_section", "status_section");
    private final ObjectMapper mapper;
    private final Map<String, Map<String, State>> devices = new ConcurrentHashMap<>();

    private static class State {
        Map<String, Object> current;
        final Map<String, Map<String, Object>> pages = new LinkedHashMap<>();
    }

    /** Validation happens before display replacement; state commits only after the terminal ACK. */
    public Object prepare(String device, Object body, String scene) {
        if (!(body instanceof Map<?, ?> raw)) return body;
        Map<String, Object> next = mapper.convertValue(raw, new TypeReference<>() { });
        boolean named = next.containsKey("page_id");
        if (!NATIVE.contains(next.get("type"))) {
            if (named || next.containsKey("back_page_id")) throw new IllegalArgumentException("返回导航仅支持原生模板页面");
            return next;
        }
        State state = state(device, scene);
        synchronized (state) {
            if (!named && next.containsKey("back_page_id")) throw new IllegalArgumentException("backPageId 必须与 pageId 一起声明");
            if (!named && state.current != null) {
                copy(state.current, next, "page_id");
                copy(state.current, next, "back_page_id");
            }
            if (!next.containsKey("page_id")) return next;
            String id = identifier(next.get("page_id"));
            if ("status_section".equals(next.get("type")) && named
                    && (state.current == null || !Objects.equals(id, state.current.get("page_id"))))
                throw new IllegalArgumentException("状态模板更新当前页面，不单独声明 pageId");
            if (!state.pages.containsKey(id) && state.pages.size() >= MAX_PAGES)
                throw new IllegalArgumentException("同一场景最多缓存32个页面");
            if (next.containsKey("back_page_id")) {
                String parent = identifier(next.get("back_page_id"));
                if (!state.pages.containsKey(parent)) throw new IllegalArgumentException("上一级页面尚未在当前场景确认显示");
                Set<String> visited = new java.util.HashSet<>();
                visited.add(id);
                while (parent != null) {
                    if (!visited.add(parent)) throw new IllegalArgumentException("页面返回关系不能形成循环");
                    Map<String, Object> page = state.pages.get(parent);
                    parent = page == null ? null : (String) page.get("back_page_id");
                }
            }
            return next;
        }
    }

    public void accepted(String device, Object body, String scene) {
        State state = state(device, scene);
        synchronized (state) {
            state.current = body instanceof Map<?, ?> raw ? mapper.convertValue(raw, new TypeReference<>() { }) : null;
            if (state.current != null && state.current.get("page_id") instanceof String id
                    && !"status_section".equals(state.current.get("type"))) {
                state.pages.put(id, state.current);
            }
        }
    }

    public Map<String, Object> parent(String device, String expectedPage, String scene) {
        Map<String, State> scopes = devices.get(device);
        State state = scopes == null ? null : scopes.get(scene == null ? "" : scene);
        if (state == null) return null;
        synchronized (state) {
            if (state.current == null
                    || !Objects.equals(expectedPage, state.current.get("page_id"))) return null;
            Map<String, Object> parent = state.pages.get(state.current.get("back_page_id"));
            return parent == null ? null : mapper.convertValue(parent, new TypeReference<>() { });
        }
    }

    public void forget(String device) { devices.remove(device); }

    private State state(String device, String scene) {
        return devices.computeIfAbsent(device, key -> new ConcurrentHashMap<>())
                .computeIfAbsent(scene == null ? "" : scene, key -> new State());
    }

    private static String identifier(Object value) {
        if (!(value instanceof String id) || !id.matches("[A-Za-z0-9_-]{1,64}"))
            throw new IllegalArgumentException("pageId/backPageId 必须是1～64位字母、数字、下划线或连字符");
        return id;
    }

    private static void copy(Map<String, Object> source, Map<String, Object> target, String key) {
        if (source.containsKey(key)) target.put(key, source.get(key));
    }
}
