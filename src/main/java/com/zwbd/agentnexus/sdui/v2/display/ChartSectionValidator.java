package com.zwbd.agentnexus.sdui.v2.display;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** UI Schema v2 chart constraints shared by static validation and the final wire boundary. */
public final class ChartSectionValidator {
    private ChartSectionValidator() {}

    public static void validate(String type, Map<?, ?> fields) {
        switch (type) {
            case "chart_section" -> {
                allowed(fields, Set.of("title", "chart_type", "points", "series"));
                String chartType = choice(fields, "line", Set.of("line", "bar", "area"));
                int limit = "bar".equals(chartType) ? 12 : 32;
                if (fields.containsKey("points") == fields.containsKey("series")) {
                    throw new IllegalArgumentException("chart_section 的 points 与 series 必须且只能提供一个");
                }
                if (fields.containsKey("points")) {
                    points(fields.get("points"), limit);
                } else {
                    List<?> groups = list(fields.get("series"), 1, 3, "series");
                    int count = -1;
                    for (Object group : groups) {
                        if (!(group instanceof Map<?, ?> series) || !series.keySet().equals(Set.of("points"))) {
                            throw new IllegalArgumentException("series 每组只能包含 points");
                        }
                        int size = points(series.get("points"), limit);
                        if (count != -1 && count != size) {
                            throw new IllegalArgumentException("series 各组点数必须一致");
                        }
                        count = size;
                    }
                }
            }
            case "distribution_section" -> {
                allowed(fields, Set.of("title", "chart_type", "values"));
                choice(fields, "donut", Set.of("donut", "pie"));
                for (Object value : list(fields.get("values"), 1, 4, "values")) {
                    if (number(value, "values") < 0) {
                        throw new IllegalArgumentException("values 必须为非负数值");
                    }
                }
            }
            case "gauge_section" -> {
                allowed(fields, Set.of("title", "value", "min", "max"));
                number(fields.get("value"), "value");
                double min = fields.containsKey("min") ? number(fields.get("min"), "min") : 0;
                double max = fields.containsKey("max") ? number(fields.get("max"), "max") : 100;
                if (min >= max) throw new IllegalArgumentException("gauge_section 的 max 必须大于 min");
            }
            default -> { }
        }
    }

    private static void allowed(Map<?, ?> fields, Set<String> names) {
        Object title = fields.get("title");
        if (title != null && (!(title instanceof String text)
                || text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 64)) {
            throw new IllegalArgumentException("title 必须为最多 64 UTF-8 bytes 的字符串");
        }
        if (!names.containsAll(fields.keySet())) {
            throw new IllegalArgumentException("图表仅支持字段 " + names);
        }
    }

    private static String choice(Map<?, ?> fields, String fallback, Set<String> choices) {
        Object value = fields.containsKey("chart_type") ? fields.get("chart_type") : fallback;
        if (!(value instanceof String text) || !choices.contains(text)) {
            throw new IllegalArgumentException("chart_type 必须为 " + choices);
        }
        return text;
    }

    private static int points(Object value, int max) {
        List<?> points = list(value, 2, max, "points");
        for (Object point : points) {
            double number = number(point, "points");
            if (number != Math.rint(number) || number < -32768 || number > 32767) {
                throw new IllegalArgumentException("points 必须为 int16 整数");
            }
        }
        return points.size();
    }

    private static List<?> list(Object value, int min, int max, String name) {
        if (!(value instanceof List<?> list) || list.size() < min || list.size() > max) {
            throw new IllegalArgumentException(name + " 数量必须为 " + min + "～" + max);
        }
        return list;
    }

    private static double number(Object value, String name) {
        if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())) {
            throw new IllegalArgumentException(name + " 必须为有限数值");
        }
        return number.doubleValue();
    }
}
