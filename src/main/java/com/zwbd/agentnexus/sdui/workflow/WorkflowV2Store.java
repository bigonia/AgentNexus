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
import java.util.Map;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class WorkflowV2Store {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public record Definition(String id, int revision, JsonNode definition) { }

    public List<Definition> list() {
        return jdbc.query("SELECT id,revision,definition FROM sdui_workflow_v2 WHERE user_id=? ORDER BY updated_at DESC LIMIT 100",
                (rs, row) -> new Definition(rs.getString(1), rs.getInt(2), read(rs.getString(3))), GlobalContext.getUserId());
    }

    public Definition require(String id) {
        return jdbc.query("SELECT id,revision,definition FROM sdui_workflow_v2 WHERE user_id=? AND id=?",
                (rs, row) -> new Definition(rs.getString(1), rs.getInt(2), read(rs.getString(3))), GlobalContext.getUserId(), id)
                .stream().findFirst().orElseThrow(() -> new OperationFailure("not_found", 404, "自动化不存在", null));
    }

    @Transactional
    public Definition save(String id, int expected, JsonNode definition) {
        String owner = GlobalContext.getUserId();
        int changed;
        if (expected == 0) {
            changed = jdbc.update("INSERT INTO sdui_workflow_v2(id,user_id,revision,definition) VALUES (?,?,1,?::jsonb) ON CONFLICT DO NOTHING",
                    id, owner, definition.toString());
        } else {
            changed = jdbc.update("UPDATE sdui_workflow_v2 SET revision=revision+1,definition=?::jsonb,updated_at=now() WHERE id=? AND user_id=? AND revision=?",
                    definition.toString(), id, owner, expected);
        }
        if (changed != 1) throw new OperationFailure("revision_conflict", 409, "修订冲突，请重新读取自动化", null);
        jdbc.update("INSERT INTO sdui_workflow_v2_revision(workflow_id,revision,definition) VALUES (?,?,?::jsonb)", id, expected + 1, definition.toString());
        return new Definition(id, expected + 1, definition.deepCopy());
    }

    public void delete(String id) {
        require(id);
        jdbc.update("DELETE FROM sdui_workflow_v2 WHERE user_id=? AND id=?", GlobalContext.getUserId(), id);
    }

    public Map<String, Object> findRequest(String id, String requestId) {
        return jdbc.query("SELECT request,result FROM sdui_workflow_v2_run WHERE user_id=? AND workflow_id=? AND request_id=?",
                (rs, row) -> Map.<String, Object>of("request", read(rs.getString(1)), "result", read(rs.getString(2))),
                GlobalContext.getUserId(), id, requestId).stream().findFirst().orElse(null);
    }

    public String createRun(String workflow, int revision, String requestId, JsonNode request) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO sdui_workflow_v2_run(id,workflow_id,user_id,revision,request_id,request,result) VALUES (?,?,?,?,?,?::jsonb,?::jsonb)",
                id, workflow, GlobalContext.getUserId(), revision, requestId, request.toString(),
                mapper.valueToTree(Map.of("runId", id, "workflowId", workflow, "revision", revision, "requestId", requestId, "state", "queued", "finished", false, "steps", List.of(), "entrypoint", request.path("event"))).toString());
        return id;
    }

    public void updateRun(String id, Object result) {
        jdbc.update("UPDATE sdui_workflow_v2_run SET result=?::jsonb WHERE id=? AND user_id=?",
                mapper.valueToTree(result).toString(), id, GlobalContext.getUserId());
    }

    public JsonNode run(String id) {
        return jdbc.query("SELECT result FROM sdui_workflow_v2_run WHERE user_id=? AND id=?",
                (rs, row) -> read(rs.getString(1)), GlobalContext.getUserId(), id).stream().findFirst()
                .orElseThrow(() -> new OperationFailure("not_found", 404, "运行记录不存在", null));
    }

    public List<JsonNode> runs(String id) {
        require(id);
        return jdbc.query("SELECT result FROM sdui_workflow_v2_run WHERE user_id=? AND workflow_id=? ORDER BY created_at DESC LIMIT 50",
                (rs, row) -> read(rs.getString(1)), GlobalContext.getUserId(), id);
    }

    public void event(String id, String workflow, String device, String state, String reason, String runId) {
        jdbc.update("""
                INSERT INTO sdui_workflow_v2_event(id,user_id,workflow_id,device_id,state,reason,run_id)
                VALUES (?,?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET state=EXCLUDED.state,
                    reason=EXCLUDED.reason,run_id=EXCLUDED.run_id
                WHERE sdui_workflow_v2_event.user_id=EXCLUDED.user_id
                """, id, GlobalContext.getUserId(), workflow, device, state, reason, runId);
    }

    public List<Map<String, Object>> events(String workflow) { return eventRows(workflow, 50); }

    public List<Map<String, Object>> latestEvent(String workflow) { return eventRows(workflow, 1); }

    private List<Map<String, Object>> eventRows(String workflow, int limit) {
        require(workflow);
        return jdbc.queryForList("""
                SELECT id AS "eventId",device_id AS "deviceId",state,reason,run_id AS "runId",created_at AS "createdAt"
                FROM sdui_workflow_v2_event WHERE user_id=? AND workflow_id=? ORDER BY created_at DESC LIMIT ?
                """, GlobalContext.getUserId(), workflow, limit);
    }

    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void interruptedRuns() {
        jdbc.update("UPDATE sdui_workflow_v2_event SET state='unknown',reason='服务重启，事件是否受理请核对运行记录；未自动重放' WHERE state='received'");
        jdbc.update("UPDATE sdui_workflow_v2_run SET result=result || '{\"state\":\"unknown\",\"finished\":true,\"reason\":\"服务重启，未重放动作；请核对设备实际状态\"}'::jsonb WHERE result->>'finished'='false' AND NOT EXISTS (SELECT 1 FROM sdui_workflow_checkpoint c WHERE c.run_id=sdui_workflow_v2_run.id AND c.state IN ('waiting','ready'))");
        jdbc.update("UPDATE sdui_workflow_checkpoint SET state='unknown' WHERE state='resuming'");
    }

    private JsonNode read(String value) {
        try { return mapper.readTree(value); }
        catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException(e); }
    }
}
