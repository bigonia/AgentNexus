package com.zwbd.agentnexus.sdui.app.external;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import com.zwbd.agentnexus.sdui.app.runtime.AppRunStore;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@Repository
@RequiredArgsConstructor
public class AppExternalStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final AppRunStore runs;

    public record Grant(String id, String owner, String installationId, int revision, JsonNode entries, boolean artifacts) { }
    public record Reservation(String runId, boolean created) { }

    public void insert(String id, String owner, String installationId, int revision, String hash,
                       JsonNode entries, boolean artifacts, Instant expires) {
        jdbc.update("""
                INSERT INTO sdui_app_external_grant(id,user_id,installation_id,revision,token_hash,entries,allow_artifacts,expires_at)
                VALUES (?,?,?,?,?,?::jsonb,?,?)
                """, id, owner, installationId, revision, hash, entries.toString(), artifacts, Timestamp.from(expires));
    }

    public Grant resolve(String installationId, String hash) {
        return jdbc.query("""
                SELECT g.id,g.user_id,g.installation_id,g.revision,g.entries,g.allow_artifacts
                FROM sdui_app_external_grant g JOIN sdui_app_installation i ON i.id=g.installation_id AND i.user_id=g.user_id
                JOIN platform_user u ON u.id=g.user_id
                WHERE g.installation_id=? AND g.token_hash=? AND g.revoked_at IS NULL AND g.expires_at>now()
                  AND i.status='installed' AND i.enabled AND i.revision=g.revision AND u.enabled
                """, (rs, row) -> new Grant(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4), read(rs.getString(5)), rs.getBoolean(6)),
                installationId, hash).stream().findFirst().orElseThrow(() -> new OperationFailure("invalid_credential", 401, "凭据无效、过期或安装已停用", null));
    }

    public void requireActive(String owner, String installationId, String grantId) {
        Long count = jdbc.queryForObject("""
                SELECT count(*) FROM sdui_app_external_grant g
                JOIN sdui_app_installation i ON i.id=g.installation_id AND i.user_id=g.user_id
                JOIN platform_user u ON u.id=g.user_id
                WHERE g.id=? AND g.user_id=? AND g.installation_id=? AND g.revoked_at IS NULL AND g.expires_at>now()
                  AND i.enabled AND i.status='installed' AND i.revision=g.revision AND u.enabled
                """, Long.class, grantId, owner, installationId);
        if (count == null || count != 1) throw new OperationFailure("credential_revoked", 401, "外部凭据或安装已失效，停止后续动作", null);
    }

    public Reservation previous(Grant grant, String requestId, String entryId, JsonNode input) {
        var rows = jdbc.query("SELECT entry_id,input,run_id FROM sdui_app_external_request WHERE grant_id=? AND request_id=?",
                (rs, row) -> new Object[]{rs.getString(1), read(rs.getString(2)), rs.getString(3)}, grant.id(), requestId);
        if (rows.isEmpty()) return null;
        Object[] row = rows.get(0);
        if (!entryId.equals(row[0]) || !input.equals(row[1])) throw new OperationFailure("request_conflict", 409, "requestId 已用于不同入口或输入", null);
        return new Reservation((String) row[2], false);
    }

    /** Receipt, run and its execution context commit together, before queue admission. */
    @Transactional
    public Reservation reserve(Grant grant, String requestId, String entryId, JsonNode rawInput,
                               String operation, JsonNode mappedInput) {
        // Serialize a grant's admission with revocation and recheck it inside this transaction.
        jdbc.queryForList("SELECT id FROM sdui_app_external_grant WHERE id=? FOR UPDATE", grant.id());
        requireActive(grant.owner(), grant.installationId(), grant.id());
        var existing = jdbc.query("SELECT entry_id,input,run_id FROM sdui_app_external_request WHERE grant_id=? AND request_id=?",
                (rs, row) -> new Object[]{rs.getString(1), read(rs.getString(2)), rs.getString(3)}, grant.id(), requestId);
        if (!existing.isEmpty()) {
            Object[] prior = existing.get(0);
            if (!entryId.equals(prior[0]) || !rawInput.equals(prior[1]))
                throw new OperationFailure("request_conflict", 409, "requestId 已用于不同入口或输入", null);
            return new Reservation((String) prior[2], false);
        }
        var run = runs.create(grant.owner(), grant.installationId(), operation, mappedInput);
        runs.context(grant.owner(), run.id(), mapper.valueToTree(Map.of("externalGrantId", grant.id(), "externalEntry", entryId)));
        jdbc.update("INSERT INTO sdui_app_external_request(grant_id,request_id,entry_id,input,run_id) VALUES (?,?,?,?::jsonb,?)",
                grant.id(), requestId, entryId, rawInput.toString(), run.id());
        return new Reservation(run.id(), true);
    }

    public List<Map<String, Object>> list(String owner, String installationId) {
        return jdbc.query("""
                SELECT id,revision,entries,allow_artifacts,created_at,expires_at,revoked_at
                FROM sdui_app_external_grant WHERE user_id=? AND installation_id=? ORDER BY created_at DESC,id LIMIT 100
                """, (rs, row) -> {
            Map<String, Object> item = new java.util.LinkedHashMap<>();
            item.put("grantId", rs.getString(1)); item.put("revision", rs.getInt(2)); item.put("entries", read(rs.getString(3)));
            item.put("allowArtifacts", rs.getBoolean(4)); item.put("createdAt", rs.getTimestamp(5).toInstant().toString());
            item.put("expiresAt", rs.getTimestamp(6).toInstant().toString());
            item.put("revokedAt", rs.getTimestamp(7) == null ? null : rs.getTimestamp(7).toInstant().toString());
            return item;
        }, owner, installationId);
    }

    public void revoke(String owner, String installationId, String grantId) {
        int count = jdbc.update("UPDATE sdui_app_external_grant SET revoked_at=COALESCE(revoked_at,now()) WHERE user_id=? AND installation_id=? AND id=?",
                owner, installationId, grantId);
        if (count != 1) throw new OperationFailure("not_found", 404, "凭据不存在", null);
    }

    public void linkArtifact(String grantId, String artifactId) {
        jdbc.update("INSERT INTO sdui_app_external_artifact(grant_id,artifact_id) VALUES (?,?) ON CONFLICT DO NOTHING", grantId, artifactId);
    }

    public boolean allowsArtifact(String grantId, String artifactId) {
        Long count = jdbc.queryForObject("SELECT count(*) FROM sdui_app_external_artifact WHERE grant_id=? AND artifact_id=?", Long.class, grantId, artifactId);
        return count != null && count == 1;
    }

    private JsonNode read(String text) {
        try { return mapper.readTree(text); }
        catch (java.io.IOException error) { throw new IllegalStateException("外部调用记录损坏", error); }
    }
}
