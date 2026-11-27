package com.zwbd.agentnexus.sdui.v2.display;

import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * v2 业务编辑器可表达的 LCD_085 Section 模板元数据。
 *
 * <p>字段结构和限制来自 {@code docs/sdui/terminal/README.md §6.1}；设备是否支持某个模板仍由
 * {@code CapabilitySchemaV2.surface.ui.sectionTypes} 判定。UI Schema v2 图表使用内置颜色，不开放图例或坐标文字。</p>
 */
@Component
public class V2SectionCatalog {

    public record Field(String name, String type, String label, Object defaultValue,
                        Integer min, Integer max, List<String> options, String description,
                        boolean required, boolean parameterizable, List<Field> children) {}

    public record Template(String type, String displayName, boolean interactive,
                           List<Field> displayFields, Map<String, Integer> constraints) {}

    private final Map<String, Template> templates = templates();

    public Optional<Template> get(String type) {
        return Optional.ofNullable(templates.get(type));
    }

    public boolean isValidType(String type) {
        return type != null && templates.containsKey(type);
    }

    public Set<String> allTypes() {
        return templates.keySet();
    }

    public Map<String, Template> all() {
        return templates;
    }

    private static Map<String, Template> templates() {
        Map<String, Template> result = new LinkedHashMap<>();
        add(result, template("text_section", "文本", false, List.of(
                field("title", "string", "标题（可选）", "", null, 64, false, true,
                        "UTF-8 最长 64 bytes"),
                field("text", "string", "正文", "", 1, 240, true, true,
                        "UTF-8 长度 1～240 bytes"))));
        add(result, template("status_section", "状态", false, List.of(
                field("title", "string", "标题（可选）", "", null, 64, false, true,
                        "UTF-8 最长 64 bytes"),
                field("value", "string", "状态值", "", 1, 64, true, true,
                        "UTF-8 长度 1～64 bytes"),
                field("description", "string", "说明（可选）", "", null, 128, false, true,
                        "UTF-8 最长 128 bytes"))));
        add(result, template("metrics_section", "指标", false,
                List.of(
                        field("title", "string", "标题（可选）", "", null, 64, false, true,
                                "UTF-8 最长 64 bytes"),
                        array("items", "指标列表", "指标数量 2～4", true, List.of(
                                field("label", "string", "标签", "", 1, 32, true, true, "UTF-8 最长 32 bytes"),
                                field("value", "string", "数值", "", 1, 32, true, true, "UTF-8 最长 32 bytes"),
                                field("unit", "string", "单位（可选）", "", null, 16, false, true,
                                        "UTF-8 最长 16 bytes")))),
                Map.of("items_min", 2, "items_max", 4)));
        add(result, template("chart_section", "趋势图", false, List.of(
                title(), choice("chart_type", "图表类型", "line", List.of("line", "bar", "area")),
                array("points", "单组数据（与 series 二选一）", "int16；折线/面积 2～32 点，柱状 2～12 点", false, List.of()),
                array("series", "多组数据（与 points 二选一）", "1～3 组，每组仅含 points，点数必须一致", false,
                        List.of(array("points", "数据点", "int16 数组", true, List.of())))),
                Map.of("points_min", 2, "points_max", 32, "bar_points_max", 12,
                        "series_min", 1, "series_max", 3, "point_min", -32768, "point_max", 32767)));
        add(result, template("distribution_section", "分布图", false, List.of(
                title(), choice("chart_type", "图表类型", "donut", List.of("donut", "pie")),
                array("values", "分布数值", "1～4 个非负数值", true, List.of())),
                Map.of("values_min", 1, "values_max", 4)));
        add(result, template("gauge_section", "仪表盘", false, List.of(
                title(), field("value", "number", "当前值", 0, null, null, true, true, "仪表数值"),
                field("min", "number", "最小值", 0, null, null, false, true, "默认 0"),
                field("max", "number", "最大值", 100, null, null, false, true, "默认 100；必须大于 min"))));
        add(result, template("menu_section", "菜单", true,
                List.of(
                        field("title", "string", "标题（可选）", "", null, 64, false, true,
                                "UTF-8 最长 64 bytes"),
                        array("items", "菜单项", "菜单项数量 1～5", true, List.of(
                                field("label", "string", "标签", "", 1, 48, true, true, "UTF-8 最长 48 bytes"),
                                field("token", "string", "交互令牌", "", 1, 95, true, true,
                                        "UTF-8 最长 95 bytes")))),
                Map.of("items_min", 1, "items_max", 5)));
        return Collections.unmodifiableMap(result);
    }

    private static Field title() {
        return field("title", "string", "标题（可选）", "", null, 64, false, true,
                "UTF-8 最长 64 bytes；单行显示，超过五个中文字符宽度左右往返滚动");
    }

    private static Field choice(String name, String label, String defaultValue, List<String> options) {
        return new Field(name, "enum", label, defaultValue, null, null, options,
                "颜色内置，不支持名称、图例或坐标文字", false, true, List.of());
    }

    private static Template template(
            String type, String label, boolean interactive, List<Field> fields) {
        return new Template(type, label, interactive, fields, Map.of());
    }

    private static Template template(
            String type, String label, boolean interactive, List<Field> fields,
            Map<String, Integer> constraints) {
        return new Template(type, label, interactive, fields, constraints);
    }

    private static void add(Map<String, Template> result, Template template) {
        result.put(template.type(), template);
    }

    private static Field field(String name, String type, String label,
            Object defaultValue, Integer min, Integer max, boolean required, boolean parameterizable,
            String description) {
        return new Field(name, type, label, defaultValue, min, max,
                null, description, required, parameterizable, List.of());
    }

    private static Field array(String name, String label, String description,
            boolean required, List<Field> children) {
        return new Field(name, "array", label, List.of(), null, null,
                null, description, required, true, children);
    }
}
