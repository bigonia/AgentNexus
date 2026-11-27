package com.zwbd.agentnexus.sdui.resource.device;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class LuaDeploymentStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public record Deployment(String id, @com.fasterxml.jackson.annotation.JsonIgnore String userId, String deviceId, String requestId, String resourceId,
            String targetSha256, String title, String state, String previousMode, String previousSha256,
            String transferJobId, JsonNode observation, JsonNode lastCommand, String error, Instant deadline, @com.fasterxml.jackson.annotation.JsonIgnore String leaseId,
            Instant createdAt, Instant updatedAt) {}

    public List<Deployment> history(String owner, String device) {
        return jdbc.query("SELECT * FROM sdui_lua_deployment WHERE user_id=? AND device_id=? ORDER BY created_at DESC,id DESC LIMIT 20",
                this::map, owner, device);
    }

    public Deployment get(String owner, String device, String id) {
        return jdbc.query("SELECT * FROM sdui_lua_deployment WHERE user_id=? AND device_id=? AND id=?",
                this::map, owner, device, id).stream().findFirst().orElseThrow(() -> new IllegalArgumentException("界面部署不存在"));
    }

    public Deployment request(String owner, String device, String request) {
        return jdbc.query("SELECT * FROM sdui_lua_deployment WHERE user_id=? AND device_id=? AND request_id=?",
                this::map, owner, device, request).stream().findFirst().orElse(null);
    }

    @org.springframework.transaction.annotation.Transactional
    public Deployment create(String owner, String device, String request, String resource, String hash, String title, JsonNode verification) {
        jdbc.queryForObject("SELECT device_id FROM sdui_device WHERE device_id=? FOR UPDATE", String.class, device);
        var existing = request(owner, device, request);
        if (existing != null) {
            if (!java.util.Objects.equals(existing.targetSha256(), hash)) throw new IllegalArgumentException("请求标识已用于其他界面配置");
            return existing;
        }
        Integer pending = jdbc.queryForObject("""
                SELECT count(*) FROM sdui_lua_deployment WHERE device_id=? AND state IN
                ('preparing','importing','selecting','awaiting_restart','restart_requested','verifying')
                """, Integer.class, device);
        if (pending != null && pending > 0) throw new IllegalStateException("设备已有未完成的界面部署，请完成部署或回退后重试");
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO sdui_lua_deployment(id,user_id,device_id,request_id,resource_id,target_sha256,title,verification,state,deadline,created_at,updated_at)
                VALUES (?,?,?,?,?,?,?,CAST(? AS jsonb),'preparing',now()+interval '30 minutes',clock_timestamp(),clock_timestamp())
                """, id, owner, device, request, resource, hash, title, verification == null ? null : verification.toString());
        return get(owner, device, id);
    }

    public JsonNode verification(Deployment d) {
        var values = jdbc.query("SELECT verification::text FROM sdui_lua_deployment WHERE id=? AND user_id=?",
                (rs, row) -> {
                    String value = rs.getString(1);
                    try { return value == null ? null : json.readTree(value); }
                    catch (java.io.IOException error) { throw new IllegalStateException("部署验证来源无法读取", error); }
                }, d.id(), d.userId());
        return values.isEmpty() ? null : values.get(0);
    }

    /** Leased by PostgreSQL, including across multiple application instances. */
    public Deployment claim() {
        String lease = UUID.randomUUID().toString();
        return jdbc.query("""
                UPDATE sdui_lua_deployment SET lease_id=?,lease_until=now()+interval '90 seconds'
                WHERE id=(SELECT d.id FROM sdui_lua_deployment d
                  WHERE d.state IN ('preparing','importing','selecting','awaiting_restart','restart_requested','verifying','active')
                    AND d.next_check_at<=now() AND (d.lease_until IS NULL OR d.lease_until<now())
                    AND NOT EXISTS (SELECT 1 FROM sdui_lua_deployment newer
                        WHERE newer.device_id=d.device_id AND newer.created_at>d.created_at)
                  ORDER BY d.next_check_at FOR UPDATE SKIP LOCKED LIMIT 1)
                RETURNING *
                """, this::map, lease).stream().findFirst().orElse(null);
    }

    public boolean transition(Deployment d, String state, String error, int nextSeconds) {
        int updated = jdbc.update("""
                UPDATE sdui_lua_deployment SET state=?,error=?,next_check_at=now()+make_interval(secs=>?),updated_at=now()
                WHERE id=? AND lease_id=? AND lease_until>now()
                """, state, error, nextSeconds, d.id(), d.leaseId());
        if (updated > 0 && "active".equals(state)) jdbc.update("""
                UPDATE sdui_lua_deployment SET state='superseded',updated_at=now()
                WHERE device_id=? AND id<>? AND state='active' AND created_at<?
                """, d.deviceId(), d.id(), java.sql.Timestamp.from(d.createdAt()));
        return updated > 0;
    }

    public void observed(Deployment d, LuaUiService.Receipt receipt, boolean capturePrevious) {
        try {
            jdbc.update("""
                    UPDATE sdui_lua_deployment SET observation=?::jsonb,
                    previous_mode=CASE WHEN ? AND previous_mode IS NULL THEN ? ELSE previous_mode END,
                    previous_sha256=CASE WHEN ? AND previous_mode IS NULL THEN ? ELSE previous_sha256 END,updated_at=now()
                    WHERE id=? AND lease_id=? AND lease_until>now()
                    """, json.writeValueAsString(receipt), capturePrevious,
                    receipt.state() == null ? null : receipt.state().path("configured").asText(), capturePrevious,
                    receipt.state() == null ? null : receipt.state().path("configured_sha256").asText(null), d.id(), d.leaseId());
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException("无法保存加载状态", e); }
    }

    public void command(Deployment d, Object receipt) {
        try {
            jdbc.update("UPDATE sdui_lua_deployment SET last_command=?::jsonb WHERE id=? AND lease_id=? AND lease_until>now()",
                    json.writeValueAsString(receipt), d.id(), d.leaseId());
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException("无法保存指令回执", e); }
    }

    public void transfer(Deployment d, String transferId) {
        jdbc.update("UPDATE sdui_lua_deployment SET transfer_job_id=? WHERE id=? AND lease_id=? AND lease_until>now()",
                transferId, d.id(), d.leaseId());
    }

    public boolean ownsLease(Deployment d) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM sdui_lua_deployment d JOIN sdui_device device ON device.device_id=d.device_id
                WHERE d.id=? AND d.lease_id=? AND d.lease_until>now() AND device.user_id=d.user_id)
                """, Boolean.class, d.id(), d.leaseId()));
    }

    public void inheritPrevious(Deployment source, Deployment target) {
        jdbc.update("""
                UPDATE sdui_lua_deployment SET previous_mode=?,previous_sha256=? WHERE id=? AND state='preparing'
                """, source.previousMode(), source.previousSha256(), target.id());
    }

    public void release(Deployment d) {
        jdbc.update("UPDATE sdui_lua_deployment SET lease_id=NULL,lease_until=NULL WHERE id=? AND lease_id=?", d.id(), d.leaseId());
    }

    public void restart(String owner, String device, String id) {
        if (jdbc.update("""
                UPDATE sdui_lua_deployment SET state='restart_requested',next_check_at=now(),updated_at=now(),deadline=now()+interval '3 minutes'
                WHERE user_id=? AND device_id=? AND id=? AND state='awaiting_restart'
                AND (lease_until IS NULL OR lease_until<now())
                """, owner, device, id) == 0) throw new IllegalStateException("部署状态已变化或正在核验，请刷新后重试");
    }

    public void verificationDeadline(Deployment d) {
        jdbc.update("UPDATE sdui_lua_deployment SET deadline=now()+interval '3 minutes' WHERE id=? AND lease_id=? AND lease_until>now()",
                d.id(), d.leaseId());
    }

    public void supersedeWaiting(String owner, String device, String id) {
        var d = get(owner, device, id);
        if (List.of("preparing", "importing", "selecting", "restart_requested", "verifying").contains(d.state()))
            throw new IllegalStateException("部署正在执行，请等待当前步骤结束");
        if ("awaiting_restart".equals(d.state()) && jdbc.update("""
                UPDATE sdui_lua_deployment SET state='superseded',updated_at=now()
                WHERE id=? AND state='awaiting_restart' AND (lease_until IS NULL OR lease_until<now())
                """, id) == 0) throw new IllegalStateException("部署正在核验，请稍后重试");
    }

    private Deployment map(ResultSet r, int row) throws SQLException {
        JsonNode observation = null, command = null;
        try {
            if (r.getString("observation") != null) observation = json.readTree(r.getString("observation"));
            if (r.getString("last_command") != null) command = json.readTree(r.getString("last_command"));
        }
        catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new SQLException("Invalid UI observation", e); }
        return new Deployment(r.getString("id"), r.getString("user_id"), r.getString("device_id"), r.getString("request_id"),
                r.getString("resource_id"), r.getString("target_sha256"), r.getString("title"), r.getString("state"),
                r.getString("previous_mode"), r.getString("previous_sha256"), r.getString("transfer_job_id"), observation,
                command, r.getString("error"), r.getTimestamp("deadline") == null ? null : r.getTimestamp("deadline").toInstant(),
                r.getString("lease_id"), r.getTimestamp("created_at").toInstant(), r.getTimestamp("updated_at").toInstant());
    }
}
