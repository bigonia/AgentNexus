package com.zwbd.agentnexus.sdui.app.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class AppCheckpointStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public record Checkpoint(String runId, String installationId, String operation, String processorId,
                             int processorRevision, String stepId, int stepIndex, JsonNode context,
                             String taskId, String state) { }

    public Checkpoint get(String userId, String runId) {
        return jdbc.query("""
                SELECT run_id,installation_id,operation,processor_id,processor_revision,step_id,step_index,context,task_id,state
                FROM sdui_app_checkpoint WHERE user_id=? AND run_id=?
                """, (rs, row) -> new Checkpoint(rs.getString("run_id"), rs.getString("installation_id"),
                rs.getString("operation"), rs.getString("processor_id"), rs.getInt("processor_revision"),
                rs.getString("step_id"), rs.getInt("step_index"), read(rs.getString("context")),
                rs.getString("task_id"), rs.getString("state")), userId, runId).stream().findFirst()
                .orElseThrow(() -> new OperationFailure("not_found", 404, "运行无处理器检查点", null));
    }

    @Transactional
    public boolean markResuming(String userId, String runId) {
        return jdbc.update("UPDATE sdui_app_checkpoint SET state='resuming',updated_at=now() WHERE user_id=? AND run_id=? AND state='ready'", userId, runId) == 1;
    }

    @Transactional
    public void markFinished(String userId, String runId) {
        jdbc.update("UPDATE sdui_app_checkpoint SET state='finished',updated_at=now() WHERE user_id=? AND run_id=? AND state='resuming'", userId, runId);
    }

    private JsonNode read(String text) {
        try { return mapper.readTree(text); }
        catch (java.io.IOException e) { throw new IllegalStateException("检查点上下文损坏", e); }
    }
}
