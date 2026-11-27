package com.zwbd.agentnexus.sdui.preview;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/** Short lived, tenant-scoped immutable candidates. Images never enter metadata rows. */
@Service
@RequiredArgsConstructor
public class LuaPreviewStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    @Transactional
    public String save(String kind, JsonNode payload, List<byte[]> images) {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", "lua-preview:" + GlobalContext.getUserId());
        Long count = jdbc.queryForObject("SELECT count(*) FROM sdui_lua_preview_record WHERE user_id=? AND expires_at>CURRENT_TIMESTAMP", Long.class, GlobalContext.getUserId());
        if (count != null && count >= 128) throw new LuaPreviewException("preview_quota: 每个用户最多保留128条有效上下文和预览，请待记录过期");
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO sdui_lua_preview_record (id,user_id,kind,payload) VALUES (?,?,?,CAST(? AS jsonb))",
                id, GlobalContext.getUserId(), kind, payload.toString());
        for (int i = 0; i < images.size(); i++) jdbc.update(
                "INSERT INTO sdui_lua_preview_image (preview_id,image_index,png) VALUES (?,?,?)", id, i, images.get(i));
        return id;
    }

    public JsonNode get(String id, String kind) {
        return jdbc.query("""
                SELECT payload::text FROM sdui_lua_preview_record
                WHERE id=? AND user_id=? AND kind=? AND expires_at>CURRENT_TIMESTAMP
                """, (rs, row) -> decode(rs.getString(1)), id, GlobalContext.getUserId(), kind).stream().findFirst()
                .orElseThrow(() -> new LuaPreviewException("preview_not_found_or_expired: 记录不存在、无权访问或已过期，请重新获取上下文和预览"));
    }

    public byte[] image(String id, int index) {
        get(id, "preview");
        return jdbc.query("SELECT png FROM sdui_lua_preview_image WHERE preview_id=? AND image_index=?",
                (rs, row) -> rs.getBytes(1), id, index).stream().findFirst()
                .orElseThrow(() -> new LuaPreviewException("preview_image_not_found"));
    }

    public void provenance(String resource, String device, JsonNode evidence) {
        jdbc.update("""
                INSERT INTO sdui_lua_preview_provenance (user_id,resource_id,device_id,payload) VALUES (?,?,?,CAST(? AS jsonb))
                ON CONFLICT (user_id,resource_id,device_id) DO UPDATE SET payload=EXCLUDED.payload,created_at=CURRENT_TIMESTAMP
                """, GlobalContext.getUserId(), resource, device, evidence.toString());
    }

    public JsonNode provenance(String resource, String device) {
        return jdbc.query("SELECT payload::text FROM sdui_lua_preview_provenance WHERE user_id=? AND resource_id=? AND device_id=?",
                (rs, row) -> decode(rs.getString(1)), GlobalContext.getUserId(), resource, device).stream().findFirst()
                .orElseThrow(() -> new LuaPreviewException("preview_required: 此设备尚无该模块的预览验证来源"));
    }

    @Scheduled(fixedDelay = 3600000)
    public void cleanup() { jdbc.update("DELETE FROM sdui_lua_preview_record WHERE expires_at<=CURRENT_TIMESTAMP"); }

    private JsonNode decode(String value) {
        try { return mapper.readTree(value); }
        catch (java.io.IOException error) { throw new IllegalStateException("预览记录无法读取", error); }
    }
}
