package com.zwbd.agentnexus.security;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** User-owned credentials with encrypted recovery and hash-based authentication. Revocation never changes resource ownership. */
@Service
@RequiredArgsConstructor
public class AgentTokenService {
    private final JdbcTemplate jdbc;
    private final PlatformUserService users;
    private final AgentTokenCipher cipher;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final SecureRandom random = new SecureRandom();

    @Transactional
    public Map<String, Object> reset(String owner) {
        users.requireEnabledForUpdate(owner);
        if (users.require(owner).administrator()) throw new IllegalStateException("管理员工作区使用管理员登录凭据");
        for (var previous : list(owner)) events.publishEvent(new UserTokenRevokedEvent((String) previous.get("id")));
        jdbc.update("DELETE FROM sdui_agent_token WHERE user_id=?", owner);
        String name = users.require(owner).name();
        Instant expiresAt = null;
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = "anx_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO sdui_agent_token(id,user_id,token_hash,name,expires_at,authoring,deployment,token_encrypted)
                VALUES (?,?,?,?,?,?,?,?)
                """, id, owner, hash(token), name, expiresAt == null ? null : Timestamp.from(expiresAt), true, true, cipher.encrypt(id, token));
        var result = new LinkedHashMap<String, Object>();
        result.put("id", id);
        result.put("userId", owner);
        result.put("name", name);
        result.put("token", token);
        result.put("expiresAt", expiresAt);
        result.put("authoring", true);
        result.put("deployment", true);
        return result;
    }

    public List<Map<String, Object>> list(String owner) {
        return jdbc.queryForList("""
                SELECT id, user_id AS "userId", name, authoring, deployment, created_at AS "createdAt",
                    expires_at AS "expiresAt", revoked_at AS "revokedAt", last_used_at AS "lastUsedAt",
                    CASE WHEN revoked_at IS NOT NULL THEN 'REVOKED'
                         WHEN expires_at<=CURRENT_TIMESTAMP THEN 'EXPIRED' ELSE 'ACTIVE' END AS status
                FROM sdui_agent_token WHERE user_id=? ORDER BY created_at DESC,id
                """, owner);
    }

    public Map<String, Object> current(String owner) {
        users.require(owner);
        var rows = jdbc.queryForList("""
                SELECT id, user_id AS "userId", name, authoring, deployment, created_at AS "createdAt",
                    expires_at AS "expiresAt", revoked_at AS "revokedAt", last_used_at AS "lastUsedAt",
                    token_encrypted,
                    CASE WHEN revoked_at IS NOT NULL THEN 'REVOKED'
                         WHEN expires_at<=CURRENT_TIMESTAMP THEN 'EXPIRED' ELSE 'ACTIVE' END AS status
                FROM sdui_agent_token WHERE user_id=? ORDER BY created_at DESC,id
                """, owner);
        if (rows.isEmpty()) return null;
        var result = new LinkedHashMap<String, Object>(rows.get(0));
        String encrypted = (String) result.remove("token_encrypted");
        result.put("token", users.require(owner).enabled() && "ACTIVE".equals(result.get("status"))
                && encrypted != null ? cipher.decrypt((String) result.get("id"), encrypted) : null);
        return result;
    }

    @Transactional
    public boolean revoke(String owner, String id) {
        boolean revoked = jdbc.update("""
                UPDATE sdui_agent_token SET revoked_at=CURRENT_TIMESTAMP
                WHERE user_id=? AND id=? AND revoked_at IS NULL
                """, owner, id) > 0;
        if (revoked) events.publishEvent(new UserTokenRevokedEvent(id));
        return revoked;
    }

    public Optional<String> owner(String token) { return identity(token).map(Identity::owner); }

    public record Identity(String owner, String clientId, boolean authoring, boolean deployment) { }

    public Optional<Identity> identity(String token) {
        var identity = jdbc.query("""
                SELECT t.user_id,t.id,t.authoring,t.deployment
                FROM sdui_agent_token t JOIN platform_user u ON u.id=t.user_id
                WHERE t.token_hash=? AND t.revoked_at IS NULL AND u.enabled
                    AND (t.expires_at IS NULL OR t.expires_at>CURRENT_TIMESTAMP)
                """, (rs, row) -> new Identity(rs.getString(1), rs.getString(2), rs.getBoolean(3), rs.getBoolean(4)),
                hash(token)).stream().findFirst();
        identity.ifPresent(value -> jdbc.update("""
                UPDATE sdui_agent_token SET last_used_at=CURRENT_TIMESTAMP
                WHERE id=? AND (last_used_at IS NULL OR last_used_at<CURRENT_TIMESTAMP-INTERVAL '1 minute')
                """, value.clientId()));
        return identity;
    }

    public Optional<Identity> identityById(String id, String owner) {
        return jdbc.query("""
                SELECT t.user_id,t.id,t.authoring,t.deployment
                FROM sdui_agent_token t JOIN platform_user u ON u.id=t.user_id
                WHERE t.id=? AND t.user_id=? AND t.revoked_at IS NULL AND u.enabled
                    AND (t.expires_at IS NULL OR t.expires_at>CURRENT_TIMESTAMP)
                """, (rs, row) -> new Identity(rs.getString(1), rs.getString(2), rs.getBoolean(3), rs.getBoolean(4)),
                id, owner).stream().findFirst();
    }

    public boolean isActive(String id, String owner) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM sdui_agent_token t JOIN platform_user u ON u.id=t.user_id
                    WHERE t.id=? AND t.user_id=? AND t.revoked_at IS NULL AND u.enabled
                        AND (t.expires_at IS NULL OR t.expires_at>CURRENT_TIMESTAMP))
                """, Boolean.class, id, owner));
    }

    private String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
