package com.zwbd.agentnexus.sdui.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** Desired installation survives connections; no credentials or runtime event tokens are stored. */
@Repository
@RequiredArgsConstructor
public class WorkflowAppStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public record App(String id, String owner, String device, int workflowRevision, JsonNode definition,
                      boolean enabled, boolean defaultApp, int order, int revision, String createdBy) { }

    private List<App> query(String condition, Object... args) {
        return jdbc.query("SELECT * FROM sdui_workflow_app " + condition, (rs, row) -> {
            JsonNode definition;
            try { definition = mapper.readTree(rs.getString("definition")); }
            catch (java.io.IOException e) { throw new IllegalStateException(e); }
            return new App(rs.getString("workflow_id"), rs.getString("user_id"), rs.getString("device_id"),
                    rs.getInt("workflow_revision"), definition, rs.getBoolean("enabled"), rs.getBoolean("is_default"),
                    rs.getInt("sort_order"), rs.getInt("revision"), rs.getString("created_by"));
        }, args);
    }

    public App find(String id) {
        return query("WHERE user_id=? AND workflow_id=?", GlobalContext.getUserId(), id).stream().findFirst().orElse(null);
    }

    public List<App> list(String device) {
        return query("WHERE user_id=? AND device_id=? ORDER BY sort_order,workflow_id", GlobalContext.getUserId(), device);
    }

    public List<App> defaults() {
        return query("WHERE workflow_id IN (SELECT DISTINCT ON (user_id,device_id) workflow_id FROM sdui_workflow_app WHERE enabled AND definition->'trigger'->>'type' <> 'external' ORDER BY user_id,device_id,is_default DESC,sort_order,workflow_id) ORDER BY user_id,device_id");
    }

    @Transactional
    public void install(WorkflowV2Store.Definition d, String device, String creator) {
        jdbc.queryForList("SELECT id FROM platform_user WHERE id=? FOR UPDATE",GlobalContext.getUserId());
        // Lock the owning definition to serialize repeated installs of this app.
        jdbc.queryForList("SELECT id FROM sdui_workflow_v2 WHERE id=? AND user_id=? FOR UPDATE", d.id(), GlobalContext.getUserId());
        jdbc.update("""
                INSERT INTO sdui_workflow_app(workflow_id,user_id,device_id,workflow_revision,definition,created_by)
                VALUES (?,?,?,?,?::jsonb,?) ON CONFLICT(workflow_id) DO UPDATE SET
                workflow_revision=EXCLUDED.workflow_revision,definition=EXCLUDED.definition,enabled=true,
                is_default=CASE WHEN EXCLUDED.definition->'trigger'->>'type' <> 'external' AND sdui_workflow_app.device_id=EXCLUDED.device_id THEN sdui_workflow_app.is_default ELSE false END,
                device_id=EXCLUDED.device_id,revision=sdui_workflow_app.revision+1,updated_at=now()
                """, d.id(), GlobalContext.getUserId(), device, d.revision(), d.definition().toString(), creator);
        // The first app becomes the boot entry. Unique index resolves concurrent first installs.
        jdbc.update("""
                UPDATE sdui_workflow_app SET is_default=true WHERE workflow_id=?
                AND definition->'trigger'->>'type' <> 'external' AND NOT EXISTS
                (SELECT 1 FROM sdui_workflow_app WHERE user_id=? AND device_id=? AND is_default)
                """, d.id(), GlobalContext.getUserId(), device);
    }

    public void disable(String id) {
        jdbc.update("UPDATE sdui_workflow_app SET enabled=false,revision=revision+1,updated_at=now() WHERE user_id=? AND workflow_id=? AND enabled",
                GlobalContext.getUserId(), id);
    }

    @Transactional
    public void configure(String id, int expected, boolean defaultApp, int order) {
        var app = find(id);
        if (app == null) throw new OperationFailure("not_found",404,"应用未安装",null);
        // Serialize device entry changes, including two concurrent default-app selections.
        jdbc.queryForList("SELECT workflow_id FROM sdui_workflow_app WHERE user_id=? AND device_id=? ORDER BY workflow_id FOR UPDATE",
                app.owner(), app.device());
        app = find(id);
        if (app.revision() != expected) throw new OperationFailure("revision_conflict",409,"应用设置已变化，请重新查询",null);
        if (defaultApp) jdbc.update("UPDATE sdui_workflow_app SET is_default=false,revision=revision+1 WHERE user_id=? AND device_id=? AND is_default AND workflow_id<>?",
                app.owner(), app.device(), id);
        jdbc.update("UPDATE sdui_workflow_app SET is_default=?,sort_order=?,revision=revision+1,updated_at=now() WHERE user_id=? AND workflow_id=?",
                defaultApp, order, app.owner(), id);
    }

    public void uninstall(String id) {
        jdbc.update("DELETE FROM sdui_workflow_app WHERE user_id=? AND workflow_id=?",GlobalContext.getUserId(),id);
    }

    public void forget(String device) {
        jdbc.update("DELETE FROM sdui_workflow_app WHERE device_id=?",device);
    }
}
