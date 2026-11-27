package com.zwbd.agentnexus.sdui.app.definition;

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
public class AppDefinitionStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public record Definition(String appId, int revision, JsonNode definition) { }

    public List<Map<String, Object>> list(int offset) {
        return jdbc.queryForList("""
                SELECT id AS "appId", revision, definition->>'name' AS name, updated_at AS "updatedAt"
                FROM sdui_app WHERE user_id=? ORDER BY updated_at DESC,id LIMIT 21 OFFSET ?
                """, GlobalContext.getUserId(), offset);
    }

    public Definition get(String id, Integer revision) {
        String sql = revision == null
                ? "SELECT id,revision,definition FROM sdui_app WHERE user_id=? AND id=?"
                : "SELECT app_id AS id,revision,definition FROM sdui_app_revision WHERE user_id=? AND app_id=? AND revision=?";
        Object[] args = revision == null ? new Object[]{GlobalContext.getUserId(), id} : new Object[]{GlobalContext.getUserId(), id, revision};
        return jdbc.query(sql, (rs, row) -> new Definition(rs.getString("id"), rs.getInt("revision"), read(rs.getString("definition"))), args)
                .stream().findFirst().orElseThrow(() -> new OperationFailure("not_found", 404, "业务或修订不存在", null));
    }

    @Transactional
    public Definition save(String id, int expected, JsonNode definition) {
        if (id == null) id = UUID.randomUUID().toString();
        String user = GlobalContext.getUserId();
        int changed = expected == 0
                ? jdbc.update("INSERT INTO sdui_app(id,user_id,definition) VALUES (?,?,?::jsonb) ON CONFLICT DO NOTHING", id, user, definition.toString())
                : jdbc.update("UPDATE sdui_app SET revision=revision+1,definition=?::jsonb,updated_at=now() WHERE id=? AND user_id=? AND revision=?", definition.toString(), id, user, expected);
        if (changed != 1) throw new OperationFailure("revision_conflict", 409, "业务修订已变化，请 app_get 后合并，禁止静默覆盖", null);
        jdbc.update("INSERT INTO sdui_app_revision(app_id,user_id,revision,definition) VALUES (?,?,?,?::jsonb)", id, user, expected + 1, definition.toString());
        return new Definition(id, expected + 1, definition.deepCopy());
    }

    private JsonNode read(String text) {
        try { return mapper.readTree(text); }
        catch (java.io.IOException e) { throw new IllegalStateException("业务定义损坏", e); }
    }
}
