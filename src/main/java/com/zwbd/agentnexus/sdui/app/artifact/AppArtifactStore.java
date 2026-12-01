package com.zwbd.agentnexus.sdui.app.artifact;

import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class AppArtifactStore {
    private final JdbcTemplate jdbc;

    public record Artifact(String id, String kind, String mime, long size, String hash, String status, Instant expiresAt) { }

    @Transactional
    public Artifact insert(String userId, String kind, String mime, long size, String hash, Instant expiresAt) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO sdui_app_artifact(id,user_id,kind,mime,size,hash,status,expires_at)
                VALUES (?,?,?,?,?,?,'ready',?)
                """, id, userId, kind, mime, size, hash, java.sql.Timestamp.from(expiresAt));
        return new Artifact(id, kind, mime, size, hash, "ready", expiresAt);
    }

    public Optional<Artifact> findByHash(String userId, String hash) {
        return jdbc.query("""
                SELECT id,kind,mime,size,hash,status,expires_at FROM sdui_app_artifact
                WHERE user_id=? AND hash=? AND status='ready' ORDER BY created_at DESC LIMIT 1
                """, (rs, row) -> row(rs), userId, hash).stream().findFirst();
    }

    public Artifact get(String userId, String id) {
        return jdbc.query("""
                SELECT id,kind,mime,size,hash,status,expires_at FROM sdui_app_artifact
                WHERE user_id=? AND id=?
                """, (rs, row) -> row(rs), userId, id).stream().findFirst()
                .orElseThrow(() -> new OperationFailure("not_found", 404, "产物不存在", null));
    }

    @Transactional
    public String retain(String userId, String artifactId, String holder) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO sdui_app_artifact_reference(id,artifact_id,user_id,holder) VALUES (?,?,?,?) ON CONFLICT (user_id,artifact_id,holder) DO NOTHING",
                id, artifactId, userId, holder);
        return jdbc.queryForObject("SELECT id FROM sdui_app_artifact_reference WHERE user_id=? AND artifact_id=? AND holder=?", String.class, userId, artifactId, holder);
    }

    @Transactional
    public void release(String userId, String referenceId) {
        jdbc.update("DELETE FROM sdui_app_artifact_reference WHERE id=? AND user_id=?", referenceId, userId);
    }

    public void releaseHolder(String userId, String holder) {
        jdbc.update("DELETE FROM sdui_app_artifact_reference WHERE user_id=? AND holder=?", userId, holder);
    }

    public void refreshExpiry(String userId, String artifactId, Instant expires) {
        jdbc.update("UPDATE sdui_app_artifact SET expires_at=GREATEST(expires_at,?) WHERE user_id=? AND id=?", java.sql.Timestamp.from(expires), userId, artifactId);
    }

    /** 回收已过期且无有效引用的产物，返回回收数量。 */
    @Transactional
    public int reclaimExpired(String userId, Instant now) {
        return jdbc.update("""
                DELETE FROM sdui_app_artifact
                WHERE user_id=? AND status='ready' AND expires_at < ?
                  AND NOT EXISTS (SELECT 1 FROM sdui_app_artifact_reference r WHERE r.artifact_id = sdui_app_artifact.id)
                """, userId, java.sql.Timestamp.from(now));
    }

    private Artifact row(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Artifact(rs.getString("id"), rs.getString("kind"), rs.getString("mime"), rs.getLong("size"),
                rs.getString("hash"), rs.getString("status"), rs.getTimestamp("expires_at").toInstant());
    }
}
