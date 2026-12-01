package com.zwbd.agentnexus.sdui.v2.business;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** Native page limits shared by compilation, installation and value patches. */
public final class LocalPageLayout {
    private LocalPageLayout() {}
    public static final Set<String> NATIVE = Set.of("text_section", "status_section", "metrics_section", "menu_section");
    public static boolean preloadable(String type, Map<String, Object> fields) {
        if (!NATIVE.contains(type)) return false;
        Map<String, Object> body = new LinkedHashMap<>(fields); body.put("type", type);
        try { validate(body); return true; } catch (IllegalArgumentException error) { return false; }
    }
    private static void text(Object value, int min, int max) {
        if (!(value instanceof String s) || s.getBytes(StandardCharsets.UTF_8).length < min
                || s.getBytes(StandardCharsets.UTF_8).length > max) throw new IllegalArgumentException("页面字符串长度不符合 " + min + "～" + max + " 字节限制");
    }
    public static void validate(Map<String, Object> body) {
        String type = Objects.toString(body.get("type"), "");
        if (!NATIVE.contains(type)) throw new IllegalArgumentException("预载只支持原生模板");
        Set<String> allowed = switch (type) {
            case "text_section" -> Set.of("type", "title", "text");
            case "status_section" -> Set.of("type", "state", "text");
            default -> Set.of("type", "title", "items");
        };
        if (!allowed.containsAll(body.keySet())) throw new IllegalArgumentException("页面包含未声明字段");
        if (body.containsKey("title")) text(body.get("title"), 0, 64);
        if (type.equals("text_section")) text(body.get("text"), 1, 240);
        else if (type.equals("status_section")) {
            text(body.get("text"), 1, 64);
            if (!Set.of("doing", "success", "fail").contains(body.get("state"))) throw new IllegalArgumentException("状态页面 state 无效");
        } else {
            boolean menu = type.equals("menu_section");
            if (!(body.get("items") instanceof List<?> items) || items.isEmpty() || items.size() > (menu ? 5 : 4))
                throw new IllegalArgumentException("菜单最多5项，指标最多4项，且不能为空");
            for (Object raw : items) {
                if (!(raw instanceof Map<?, ?> item)) throw new IllegalArgumentException("页面条目必须为对象");
                if (!(menu ? Set.of("label", "token") : Set.of("label", "value", "unit")).containsAll(item.keySet()))
                    throw new IllegalArgumentException("页面条目包含未知字段");
                text(item.get("label"), 1, menu ? 48 : 32);
                text(item.get(menu ? "token" : "value"), 1, menu ? 95 : 32);
                if (!menu && item.containsKey("unit")) text(item.get("unit"), 0, 16);
            }
        }
    }
    public static BusinessPage declare(String id, String scene, String parent, Map<String, Object> body) {
        Map<String, String> values = new LinkedHashMap<>();
        @SuppressWarnings("unchecked") Map<String, Object> template = (Map<String, Object>) variables(body, null, values);
        return new BusinessPage(id, scene, parent, template, values);
    }
    private static Object variables(Object value, String field, Map<String, String> values) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, item) -> result.put(key.toString(), variables(item, key.toString(), values)));
            return result;
        }
        if (value instanceof List<?> list) return list.stream().map(item -> variables(item, null, values)).toList();
        if (field != null && Set.of("title", "text", "label", "value", "unit").contains(field) && value instanceof String s) {
            String key = "v" + values.size(); values.put(key, s); return "{" + key + "}";
        }
        return value;
    }
    @SuppressWarnings("unchecked")
    public static Map<String, Object> resolve(BusinessPage page, Map<String, String> values) {
        return (Map<String, Object>) replace(page.body(), values);
    }
    private static Object replace(Object item, Map<String, String> values) {
        if (item instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, value) -> result.put(key.toString(), replace(value, values))); return result;
        }
        if (item instanceof List<?> list) return list.stream().map(value -> replace(value, values)).toList();
        if (item instanceof String s && s.matches("\\{[A-Za-z0-9_-]{1,64}}")) {
            String value = values.get(s.substring(1, s.length() - 1));
            if (value == null) throw new IllegalArgumentException("页面变量缺少初值：" + s);
            return value;
        }
        return item;
    }
    public static Map<String, String> valuesFor(BusinessPage page, Map<String, Object> body) {
        Map<String, String> result = new LinkedHashMap<>();
        return match(page.body(), body, result) ? result : null;
    }
    private static boolean match(Object template, Object actual, Map<String, String> values) {
        if (template instanceof String s && s.matches("\\{[A-Za-z0-9_-]{1,64}}")) {
            if (!(actual instanceof String text)) return false;
            String key = s.substring(1, s.length() - 1);
            String previous = values.put(key, text); return previous == null || previous.equals(text);
        }
        if (template instanceof Map<?, ?> map) {
            if (!(actual instanceof Map<?, ?> other) || !map.keySet().equals(other.keySet())) return false;
            return map.entrySet().stream().allMatch(e -> match(e.getValue(), other.get(e.getKey()), values));
        }
        if (template instanceof List<?> list) {
            if (!(actual instanceof List<?> other) || list.size() != other.size()) return false;
            for (int i = 0; i < list.size(); i++) if (!match(list.get(i), other.get(i), values)) return false;
            return true;
        }
        return Objects.equals(template, actual);
    }
}
