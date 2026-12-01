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
    private com.zwbd.agentnexus.sdui.app.artifact.AppArtifactService artifacts;
    @org.springframework.beans.factory.annotation.Autowired
    public void setArtifacts(com.zwbd.agentnexus.sdui.app.artifact.AppArtifactService artifacts) { this.artifacts = artifacts; }

    public record Installation(String id, String appId, int revision, JsonNode roleBindings,
                               boolean enabled, String status, JsonNode state) { }

    public record DeviceState(String deviceId, String role, String status, String error) { }

    @Transactional
    public Installation create(String id, String userId, String appId, int revision, String requestId,
                               Map<String, String> roleBindings, JsonNode initialState, List<DeviceState> devices) {
        if (id == null) id = UUID.randomUUID().toString();
        if (artifacts != null && initialState != null) artifacts.validateAudioReferences(userId, initialState);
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
        if (artifacts != null && initialState != null) artifacts.retainAudioReferences(userId, initialState, "state:" + id);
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
        int changed = jdbc.update("UPDATE sdui_app_installation SET enabled=?,updated_at=now() WHERE user_id=? AND id=? AND status='installed'",
                enabled, userId, installationId);
        if (changed != 1) throw new OperationFailure("not_found", 404, "安装不存在", null);
        return get(userId, installationId);
    }

    @Transactional
    public Installation uninstall(String userId, String installationId) {
        int changed = jdbc.update("UPDATE sdui_app_installation SET status='uninstalled',enabled=false,updated_at=now() WHERE user_id=? AND id=? AND status='installed'",
                userId, installationId);
        if (changed != 1) throw new OperationFailure("state_conflict", 409, "安装不存在或已卸载", null);
        jdbc.update("DELETE FROM sdui_app_artifact_reference WHERE user_id=? AND holder=?", userId, "state:" + installationId);
        return get(userId, installationId);
    }

    /** 实例状态读写：state.set 在本安装串行上下文内提交，供后续交互读取。 */
    @Transactional
    public JsonNode setState(String installationId, JsonNode state) {
        jdbc.update("UPDATE sdui_app_installation SET state=?::jsonb,updated_at=now() WHERE id=?", state.toString(), installationId);
        return state.deepCopy();
    }

    public boolean referencesResource(String userId, String resourceId) {
        return jdbc.query("""
                SELECT r.definition FROM sdui_app_installation i
                JOIN sdui_app_revision r ON r.app_id=i.app_id AND r.user_id=i.user_id AND r.revision=i.revision
                WHERE i.user_id=? AND i.status='installed'
                """, (rs, row) -> read(rs.getString(1)), userId).stream().anyMatch(definition -> referencesResource(definition, resourceId));
    }

    private boolean referencesResource(JsonNode value, String resourceId) {
        if (value.isObject() && value.has("resourceId")) {
            JsonNode id = value.path("resourceId");
            if (id.isObject() && id.size() == 1 && id.has("literal")) id = id.path("literal");
            if (id.isTextual() && id.asText().equals(resourceId)) return true;
        }
        if (value.isContainerNode()) for (JsonNode child : value) if (referencesResource(child, resourceId)) return true;
        return false;
    }

    public boolean runtimeReady(String installationId) {
        Boolean ready = jdbc.queryForObject("SELECT NOT EXISTS (SELECT 1 FROM sdui_app_install_device WHERE installation_id=? AND (status<>'ready' OR NOT restorable))", Boolean.class, installationId);
        return Boolean.TRUE.equals(ready);
    }

    public boolean ownerEnabled(String userId) {
        Long count = jdbc.queryForObject("SELECT count(*) FROM platform_user WHERE id=? AND enabled", Long.class, userId);
        return count != null && count == 1;
    }

    public Map<String, String> roleBindings(Installation installation) {
        Map<String, String> result = new LinkedHashMap<>();
        installation.roleBindings().fields().forEachRemaining(e -> result.put(e.getKey(), e.getValue().asText()));
        return result;
    }

    public List<Installation> list(String userId, String appId, int offset) {
        return jdbc.query("""
                SELECT id,app_id,revision,role_bindings,enabled,status,state FROM sdui_app_installation
                WHERE user_id=? AND app_id=? ORDER BY created_at DESC,id LIMIT 21 OFFSET ?
                """, (rs, row) -> row(rs), userId, appId, offset);
    }

    public List<Installation> forDevice(String userId, String deviceId) {
        return jdbc.query("""
                SELECT i.id,i.app_id,i.revision,i.role_bindings,i.enabled,i.status,i.state
                FROM sdui_app_installation i JOIN sdui_app_install_device d ON d.installation_id=i.id
                WHERE i.user_id=? AND d.device_id=? AND i.status='installed' ORDER BY i.created_at,i.id
                """, (rs, row) -> row(rs), userId, deviceId);
    }

    public boolean hasInactiveProjection(String userId, String deviceId) {
        Long count = jdbc.queryForObject("""
                SELECT count(*) FROM sdui_app_installation i JOIN sdui_app_install_device d ON d.installation_id=i.id
                WHERE i.user_id=? AND d.device_id=? AND d.projection IS NOT NULL AND (NOT i.enabled OR i.status='uninstalled')
                """, Long.class, userId, deviceId);
        return count != null && count > 0;
    }

    @Transactional
    public void cancelProcessing(String userId, String installationId) {
        jdbc.update("""
                UPDATE sdui_workflow_task SET state='cancelled',reason='统一安装已停用',updated_at=now()
                WHERE user_id=? AND state IN ('pending','leased') AND id IN
                  (SELECT task_id FROM sdui_app_checkpoint WHERE user_id=? AND installation_id=? AND state IN ('waiting','ready'))
                """, userId, userId, installationId);
        jdbc.update("UPDATE sdui_app_checkpoint SET state='cancelled',updated_at=now() WHERE user_id=? AND installation_id=? AND state IN ('waiting','ready')", userId, installationId);
        jdbc.update("UPDATE sdui_app_run SET status='cancelled',error='统一安装已停用',updated_at=now() WHERE user_id=? AND installation_id=? AND status='waiting_processor'", userId, installationId);
        jdbc.update("DELETE FROM sdui_app_artifact_reference WHERE user_id=? AND holder IN (SELECT 'run:' || id FROM sdui_app_run WHERE user_id=? AND installation_id=? AND status='cancelled')", userId, userId, installationId);
    }

    public void saveProjection(String installationId, String deviceId, JsonNode projection) {
        jdbc.update("UPDATE sdui_app_install_device SET projection=?::jsonb,status='pending',restorable=true,error=NULL,updated_at=now() WHERE installation_id=? AND device_id=?",
                projection.toString(), installationId, deviceId);
    }

    public void deviceState(String installationId, DeviceState state) {
        jdbc.update("UPDATE sdui_app_install_device SET status=?,error=?,restorable=false,updated_at=now() WHERE installation_id=? AND device_id=?",
                state.status(), state.error(), installationId, state.deviceId());
    }

    public void allowRestore(String installationId, String deviceId, boolean allowed) {
        jdbc.update("UPDATE sdui_app_install_device SET restorable=? WHERE installation_id=? AND device_id=?", allowed, installationId, deviceId);
    }

    public void deviceResult(String installationId, String deviceId, boolean ok, String error) {
        jdbc.update("UPDATE sdui_app_install_device SET status=?,error=?,updated_at=now() WHERE installation_id=? AND device_id=?",
                ok ? "ready" : "failed", error, installationId, deviceId);
    }

    public JsonNode projection(String installationId, String deviceId) {
        return jdbc.query("SELECT projection FROM sdui_app_install_device WHERE installation_id=? AND device_id=?",
                (rs, row) -> rs.getString("projection") == null ? mapper.createObjectNode() : read(rs.getString("projection")),
                installationId, deviceId).stream().findFirst().orElse(mapper.createObjectNode());
    }

    public record TerminalInstallation(String id, JsonNode projection) { }

    public List<TerminalInstallation> activeForDevice(String userId, String deviceId) {
        return jdbc.query("""
                SELECT i.id,d.projection FROM sdui_app_installation i
                JOIN sdui_app_install_device d ON d.installation_id=i.id
                JOIN platform_user u ON u.id=i.user_id AND u.enabled
                WHERE i.user_id=? AND d.device_id=? AND i.enabled AND i.status='installed'
                  AND d.projection IS NOT NULL AND d.restorable
                ORDER BY i.created_at,i.id
                """, (rs, row) -> new TerminalInstallation(rs.getString("id"), read(rs.getString("projection"))), userId, deviceId);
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
