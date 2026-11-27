package com.zwbd.agentnexus.sdui.resource.catalog;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

/** Tenant-owned presentation metadata; terminal field declarations are kept separately. */
@Service
@RequiredArgsConstructor
public class CustomPageLibraryService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    public record Page(String moduleSha256, String type, String uiSchemaHash, String name, String description,
                       Map<String, String> fieldLabels, JsonNode descriptor) {}
    public record Presentation(String name, String description, Map<String, String> fieldLabels) {}

    public List<Page> list() {
        return jdbc.query("SELECT * FROM sdui_custom_page WHERE user_id = ? ORDER BY name, section_type",
                (rs, row) -> new Page(rs.getString("module_sha256"), rs.getString("section_type"), rs.getString("ui_schema_hash"),
                        rs.getString("name"), rs.getString("description"), labels(rs.getString("field_labels")),
                        json(rs.getString("descriptor"))), GlobalContext.getUserId());
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void discover(String device, String moduleHash, String schemaHash, JsonNode sections) {
        if (moduleHash == null || !moduleHash.matches("[0-9a-f]{64}") || !sections.isArray()) return;
        jdbc.update("""
                INSERT INTO sdui_device_page_module (user_id, device_id, ui_schema_hash, boot_sha256)
                VALUES (?, ?, ?, ?) ON CONFLICT (user_id, device_id) DO UPDATE
                SET ui_schema_hash = EXCLUDED.ui_schema_hash, boot_sha256 = EXCLUDED.boot_sha256
                """, GlobalContext.getUserId(), device, schemaHash, moduleHash);
        for (JsonNode section : sections) {
            String type = section.path("type").asText("");
            if (!type.startsWith("custom.") || type.length() > 128) continue;
            String title = section.path("title").asText(type);
            if (title.isBlank() || title.length() > 200) title = type;
            jdbc.update("""
                    INSERT INTO sdui_custom_page (user_id, module_sha256, section_type, ui_schema_hash, name, descriptor)
                    VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb))
                    ON CONFLICT (user_id, module_sha256, section_type) DO UPDATE
                    SET ui_schema_hash = EXCLUDED.ui_schema_hash, descriptor = EXCLUDED.descriptor, updated_at = CURRENT_TIMESTAMP
                    """, GlobalContext.getUserId(), moduleHash, type, schemaHash, title, section.toString());
        }
    }

    public String moduleFor(String device, String schemaHash) {
        return jdbc.query("SELECT boot_sha256 FROM sdui_device_page_module WHERE user_id = ? AND device_id = ? AND ui_schema_hash = ?",
                (rs, row) -> rs.getString(1), GlobalContext.getUserId(), device, schemaHash).stream().findFirst().orElse(null);
    }

    @Transactional
    public Page update(String module, String type, Presentation value) {
        Page existing = list().stream().filter(p -> p.moduleSha256().equals(module) && p.type().equals(type)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("自定义页面不存在"));
        if (value == null || value.name() == null || value.name().isBlank() || value.name().length() > 200
                || value.description() == null || value.description().length() > 2000 || value.fieldLabels() == null)
            throw new IllegalArgumentException("请填写页面名称，说明最多 2000 字符");
        var names = new java.util.HashSet<String>();
        existing.descriptor().path("fields").forEach(f -> names.add(f.path("name").asText()));
        value.fieldLabels().forEach((name, label) -> {
            if (!names.contains(name) || label == null || label.isBlank() || label.length() > 200)
                throw new IllegalArgumentException("字段名称或标签不合法：" + name);
        });
        jdbc.update("""
                UPDATE sdui_custom_page SET name = ?, description = ?, field_labels = CAST(? AS jsonb), updated_at = CURRENT_TIMESTAMP
                WHERE user_id = ? AND module_sha256 = ? AND section_type = ?
                """, value.name().trim(), value.description().trim(), encode(value.fieldLabels()), GlobalContext.getUserId(), module, type);
        return new Page(module, type, existing.uiSchemaHash(), value.name().trim(), value.description().trim(),
                Map.copyOf(value.fieldLabels()), existing.descriptor());
    }

    private Map<String, String> labels(String value) {
        try { return mapper.readValue(value, new TypeReference<>() {}); }
        catch (java.io.IOException e) { throw new IllegalStateException("页面展示信息读取失败", e); }
    }
    private JsonNode json(String value) {
        try { return mapper.readTree(value); }
        catch (java.io.IOException e) { throw new IllegalStateException("页面模板读取失败", e); }
    }
    private String encode(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (java.io.IOException e) { throw new IllegalArgumentException("页面展示信息无效", e); }
    }
}
