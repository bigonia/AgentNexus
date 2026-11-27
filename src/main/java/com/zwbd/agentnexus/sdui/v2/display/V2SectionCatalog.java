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
 * {@code CapabilitySchemaV2.surface.ui.sectionTypes} 判定。原生模板为文本、指标卡、
 * 菜单及简单执行状态四类，使用终端固定外观，不提供图表、仪表盘与主题配置。</p>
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
        add(result, template("status_section", "执行状态", false, List.of(
                new Field("state", "string", "状态", "doing", null, null,
                        List.of("doing", "success", "fail"), "终端本地循环动画", true, true, List.of()),
                field("text", "string", "文字", "Thinking", 1, 64, true, true, "UTF-8 最长 64 bytes；单行超长滚动"))));
        add(result, template("text_section", "文本", false, List.of(
                field("title", "string", "标题（可选）", "", null, 64, false, true,
                        "UTF-8 最长 64 bytes"),
                field("text", "string", "正文", "", 1, 240, true, true,
                        "UTF-8 长度 1～240 bytes"))));
        add(result, template("metrics_section", "指标", false,
                List.of(
                        field("title", "string", "标题（可选）", "", null, 64, false, true,
                                "UTF-8 最长 64 bytes"),
                        array("items", "指标列表", "指标数量 1～4", true, List.of(
                                field("label", "string", "标签", "", 1, 32, true, true, "UTF-8 最长 32 bytes"),
                                field("value", "string", "数值", "", 1, 32, true, true, "UTF-8 最长 32 bytes"),
                                field("unit", "string", "单位（可选）", "", null, 16, false, true,
                                        "UTF-8 最长 16 bytes")))),
                Map.of("items_min", 1, "items_max", 4)));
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
