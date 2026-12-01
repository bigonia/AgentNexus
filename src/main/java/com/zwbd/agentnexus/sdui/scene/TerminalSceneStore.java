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

    public String home(String deviceId) {
        return jdbc.query("SELECT home_installation_id FROM sdui_terminal_scene_config WHERE device_id=? AND user_id=?",
                (rs, row) -> rs.getString(1), deviceId, com.zwbd.agentnexus.common.web.GlobalContext.getUserId())
                .stream().filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    public void home(String deviceId, String owner, String installationId) {
        save(deviceId, owner, settings(deviceId));
        jdbc.update("UPDATE sdui_terminal_scene_config SET home_installation_id=?,updated_at=now() WHERE device_id=? AND user_id=?",
                installationId, deviceId, owner);
    }

    @org.springframework.transaction.annotation.Transactional
    public void configureApps(String deviceId, String owner, Settings settings, String home) {
        save(deviceId, owner, settings);
        jdbc.update("UPDATE sdui_terminal_scene_config SET home_installation_id=?,updated_at=now() WHERE device_id=? AND user_id=?", home, deviceId, owner);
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
