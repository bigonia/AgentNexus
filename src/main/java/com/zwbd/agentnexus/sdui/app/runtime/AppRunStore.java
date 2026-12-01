package com.zwbd.agentnexus.sdui.app.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class AppRunStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public record Run(String id, String installationId, String operation, JsonNode input,
                      String status, JsonNode result, String error) { }

    @Transactional
    public Run create(String userId, String installationId, String operation, JsonNode input) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO sdui_app_run(id,user_id,installation_id,operation,input,status)
                VALUES (?,?,?,?,?::jsonb,'queued')
                """, id, userId, installationId, operation, input.toString());
        return new Run(id, installationId, operation, input.deepCopy(), "queued", null, null);
    }

    /** 排队 → 运行中；只在仍为 queued 时生效。 */
    @Transactional
    public boolean start(String userId, String runId) {
        return jdbc.update("UPDATE sdui_app_run SET status='running',updated_at=now() WHERE user_id=? AND id=? AND status='queued'", userId, runId) == 1;
    }

    /** 取消仍排队的运行；已在执行或已终态时返回 false。 */
    @Transactional
    public boolean cancelQueued(String userId, String runId) {
        return jdbc.update("UPDATE sdui_app_run SET status='cancelled',updated_at=now() WHERE user_id=? AND id=? AND status='queued'", userId, runId) == 1;
    }

    /** 处理器等待 → 运行中（续接）。 */
    @Transactional
    public boolean resume(String userId, String runId) {
        return jdbc.update("UPDATE sdui_app_run SET status='running',updated_at=now() WHERE user_id=? AND id=? AND status='waiting_processor'", userId, runId) == 1;
    }

    @Transactional
    public Run finish(String userId, String runId, String status, JsonNode result, String error) {
        int changed = jdbc.update("""
                UPDATE sdui_app_run SET status=?,result=?::jsonb,error=?,updated_at=now()
                WHERE user_id=? AND id=?
                """, status, result == null ? null : result.toString(), error, userId, runId);
        if (changed != 1) throw new OperationFailure("not_found", 404, "运行不存在", null);
        return get(userId, runId);
    }

    public Run get(String userId, String runId) {
        return jdbc.query("""
                SELECT id,installation_id,operation,input,status,result,error FROM sdui_app_run
                WHERE user_id=? AND id=?
                """, (rs, row) -> new Run(rs.getString("id"), rs.getString("installation_id"), rs.getString("operation"),
                read(rs.getString("input")), rs.getString("status"), rs.getString("result") == null ? null : read(rs.getString("result")),
                rs.getString("error")), userId, runId).stream().findFirst()
                .orElseThrow(() -> new OperationFailure("not_found", 404, "运行不存在", null));
    }

    public java.util.List<java.util.Map<String, Object>> list(String owner, String installationId, int offset) {
        return jdbc.query("""
                SELECT id,operation,status,error,created_at FROM sdui_app_run
                WHERE user_id=? AND installation_id=? ORDER BY created_at DESC,id LIMIT 21 OFFSET ?
                """, (rs, row) -> {
            java.util.Map<String, Object> item = new java.util.LinkedHashMap<>();
            item.put("runId", rs.getString(1)); item.put("operation", rs.getString(2)); item.put("status", rs.getString(3));
            if (rs.getString(4) != null) item.put("error", rs.getString(4));
            item.put("createdAt", rs.getTimestamp(5).toInstant().toString()); return item;
        }, owner, installationId, offset);
    }

    public void interruptInFlight() {
        jdbc.update("UPDATE sdui_app_run SET status='unknown',error='平台重启，执行结果未知，未自动重放',updated_at=now() WHERE status IN ('queued','running')");
        jdbc.update("DELETE FROM sdui_app_artifact_reference WHERE holder IN (SELECT 'run:' || id FROM sdui_app_run WHERE status='unknown')");
    }

    public void context(String userId, String runId, JsonNode context) {
        jdbc.update("UPDATE sdui_app_run SET execution_context=?::jsonb WHERE user_id=? AND id=?", context.toString(), userId, runId);
    }

    public JsonNode context(String userId, String runId) {
        return jdbc.query("SELECT execution_context FROM sdui_app_run WHERE user_id=? AND id=?",
                (rs, row) -> read(rs.getString("execution_context")), userId, runId).stream().findFirst().orElse(mapper.createObjectNode());
    }

    private JsonNode read(String text) {
        try { return mapper.readTree(text); }
        catch (java.io.IOException e) { throw new IllegalStateException("运行数据损坏", e); }
    }
}
