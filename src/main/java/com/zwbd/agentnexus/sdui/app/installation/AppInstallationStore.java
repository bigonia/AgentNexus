package com.zwbd.agentnexus.sdui.app.installation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class AppInstallationStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public record Installation(String id, String appId, int revision, JsonNode roleBindings,
                               boolean enabled, String status, JsonNode state) { }

    public record DeviceState(String deviceId, String role, String status, String error) { }

    @Transactional
    public Installation create(String id, String userId, String appId, int revision, String requestId,
                               Map<String, String> roleBindings, JsonNode initialState, List<DeviceState> devices) {
        if (id == null) id = UUID.randomUUID().toString();
        int changed = jdbc.update("""
                INSERT INTO sdui_app_installation(id,user_id,app_id,revision,request_id,role_bindings,state)
                VALUES (?,?,?,?,?,?::jsonb,?::jsonb) ON CONFLICT DO NOTHING
                """, id, userId, appId, revision, requestId, mapper.valueToTree(roleBindings).toString(),
                initialState == null ? "{}" : initialState.toString());
        if (changed != 1) throw new OperationFailure("installation_conflict", 409, "安装已存在或 requestId 冲突", null);
        for (var device : devices) {
            jdbc.update("""
                    INSERT INTO sdui_app_install_device(installation_id,device_id,role,status,error)
                    VALUES (?,?,?,?,?)
                    """, id, device.deviceId(), device.role(), device.status(), device.error());
        }
        return new Installation(id, appId, revision, mapper.valueToTree(roleBindings), true, "installed",
                initialState == null ? mapper.createObjectNode() : initialState.deepCopy());
    }

    public Installation byRequestId(String userId, String requestId) {
        if (requestId == null) return null;
        return jdbc.query("""
                SELECT id,app_id,revision,role_bindings,enabled,status,state FROM sdui_app_installation
                WHERE user_id=? AND request_id=?
                """, (rs, row) -> row(rs), userId, requestId).stream().findFirst().orElse(null);
    }

    public Installation get(String userId, String installationId) {
        return jdbc.query("""
                SELECT id,app_id,revision,role_bindings,enabled,status,state FROM sdui_app_installation
                WHERE user_id=? AND id=?
                """, (rs, row) -> row(rs), userId, installationId).stream().findFirst()
                .orElseThrow(() -> new OperationFailure("not_found", 404, "安装不存在", null));
    }

    public List<DeviceState> devices(String installationId) {
        return jdbc.query("""
                SELECT device_id,role,status,error FROM sdui_app_install_device WHERE installation_id=? ORDER BY device_id
                """, (rs, row) -> new DeviceState(rs.getString("device_id"), rs.getString("role"),
                rs.getString("status"), rs.getString("error")), installationId);
    }

    @Transactional
    public Installation setEnabled(String userId, String installationId, boolean enabled) {
        int changed = jdbc.update("UPDATE sdui_app_installation SET enabled=?,updated_at=now() WHERE user_id=? AND id=?",
                enabled, userId, installationId);
        if (changed != 1) throw new OperationFailure("not_found", 404, "安装不存在", null);
        return get(userId, installationId);
    }

    @Transactional
    public Installation uninstall(String userId, String installationId) {
        int changed = jdbc.update("UPDATE sdui_app_installation SET status='uninstalled',enabled=false,updated_at=now() WHERE user_id=? AND id=? AND status='installed'",
                userId, installationId);
        if (changed != 1) throw new OperationFailure("state_conflict", 409, "安装不存在或已卸载", null);
        return get(userId, installationId);
    }

    /** 实例状态读写：state.set 在本安装串行上下文内提交，供后续交互读取。 */
    @Transactional
    public JsonNode setState(String installationId, JsonNode state) {
        jdbc.update("UPDATE sdui_app_installation SET state=?::jsonb,updated_at=now() WHERE id=?", state.toString(), installationId);
        return state.deepCopy();
    }

    public Map<String, String> roleBindings(Installation installation) {
        Map<String, String> result = new LinkedHashMap<>();
        installation.roleBindings().fields().forEachRemaining(e -> result.put(e.getKey(), e.getValue().asText()));
        return result;
    }

    private Installation row(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Installation(rs.getString("id"), rs.getString("app_id"), rs.getInt("revision"),
                read(rs.getString("role_bindings")), rs.getBoolean("enabled"), rs.getString("status"),
                read(rs.getString("state")));
    }

    private JsonNode read(String text) {
        try { return mapper.readTree(text); }
        catch (java.io.IOException e) { throw new IllegalStateException("安装数据损坏", e); }
    }
}
