package com.zwbd.agentnexus.security;

import com.zwbd.agentnexus.common.web.GlobalContext;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Resource owners. These users deliberately have no password or platform login capability. */
@Service
@RequiredArgsConstructor
public class PlatformUserService {
    private final JdbcTemplate jdbc;

    public record UserView(String id, String name, boolean enabled, Instant createdAt, Instant updatedAt, Instant closedAt, boolean administrator,
                           long deviceCount, long activeTokenCount) { }

    private static final String SELECT = """
            SELECT u.*,
                (SELECT count(*) FROM sdui_device d WHERE d.user_id=u.id) AS device_count,
                (SELECT count(*) FROM sdui_agent_token t WHERE t.user_id=u.id AND t.revoked_at IS NULL
                    AND (t.expires_at IS NULL OR t.expires_at>CURRENT_TIMESTAMP)) AS active_token_count
            FROM platform_user u
            """;

    public List<UserView> list() {
        return jdbc.query(SELECT + " WHERE NOT u.administrator ORDER BY u.created_at DESC, u.id", (rs, row) -> view(rs));
    }

    public UserView require(String id) {
        return jdbc.query(SELECT + " WHERE u.id=?", (rs, row) -> view(rs), id).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "用户不存在"));
    }

    @Transactional
    public UserView create(String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO platform_user(id,name) VALUES (?,?)", id, validName(name));
        return require(id);
    }

    @Transactional
    public UserView update(String id, String name, Boolean enabled) {
        lock(id);
        if (require(id).administrator()) throw new IllegalStateException("管理员工作区不能作为普通用户修改或注销");
        if (require(id).closedAt() != null) throw new IllegalStateException("用户已注销，不能修改或重新启用");
        if (name != null) jdbc.update("UPDATE platform_user SET name=?,updated_at=CURRENT_TIMESTAMP WHERE id=?", validName(name), id);
        if (enabled != null) jdbc.update("UPDATE platform_user SET enabled=?,updated_at=CURRENT_TIMESTAMP WHERE id=?", enabled, id);
        return require(id);
    }

    /** Serialize credential creation and device claiming with disabling the owner. */
    public void requireEnabledForUpdate(String id) {
        if (!lock(id)) throw new IllegalStateException("用户已停用");
    }

    @Transactional
    public UserView administratorWorkspace() {
        if (!PlatformAccess.isAdmin()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "需要管理员权限");
        String id = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication().getName();
        jdbc.update("INSERT INTO platform_user(id,name,administrator) VALUES (?, ?, true) ON CONFLICT(id) DO NOTHING", id, "管理员工作区");
        return require(id);
    }

    public UserView current() { return require(GlobalContext.getUserId()); }

    private boolean lock(String id) {
        return jdbc.query("SELECT enabled FROM platform_user WHERE id=? FOR UPDATE", (rs, row) -> rs.getBoolean(1), id)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "用户不存在"));
    }

    private String validName(String name) {
        if (name == null || name.isBlank() || name.trim().length() > 100)
            throw new IllegalArgumentException("用户名称不能为空且不能超过100个字符");
        return name.trim();
    }

    private static UserView view(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new UserView(rs.getString("id"), rs.getString("name"), rs.getBoolean("enabled"),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant(),
                rs.getTimestamp("closed_at") == null ? null : rs.getTimestamp("closed_at").toInstant(),
                rs.getBoolean("administrator"), rs.getLong("device_count"), rs.getLong("active_token_count"));
    }
}
