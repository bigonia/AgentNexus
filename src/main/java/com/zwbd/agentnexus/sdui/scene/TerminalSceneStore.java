package com.zwbd.agentnexus.sdui.scene;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Device-scoped configuration; ownership is checked before entering the device lane. */
@Repository
@RequiredArgsConstructor
public class TerminalSceneStore {
    public record Settings(boolean enabled, String navigationTrigger,
                           List<String> order, String navigationToken) {
        public Settings {
            order = order == null ? List.of() : List.copyOf(order);
        }
    }
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public Settings settings(String deviceId) {
        return jdbc.query("SELECT settings FROM sdui_terminal_scene_config WHERE device_id=?",
                (rs, row) -> decode(rs.getString(1)), deviceId).stream().findFirst()
                .orElse(new Settings(true, null, List.of(), null));
    }

    public void save(String deviceId, String owner, Settings settings) {
        try {
            jdbc.update("""
                    INSERT INTO sdui_terminal_scene_config(device_id,user_id,settings) VALUES (?,?,?)
                    ON CONFLICT(device_id) DO UPDATE SET user_id=EXCLUDED.user_id,
                    settings=EXCLUDED.settings,updated_at=CURRENT_TIMESTAMP
                    """, deviceId, owner, json.writeValueAsString(settings));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("无法保存场景配置", e);
        }
    }

    private Settings decode(String value) {
        try { return json.readValue(value, Settings.class); }
        catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("场景配置无法读取", e);
        }
    }

    public void forget(String deviceId) {
        jdbc.update("DELETE FROM sdui_terminal_scene_config WHERE device_id=?", deviceId);
    }
}
