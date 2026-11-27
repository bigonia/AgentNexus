package com.zwbd.agentnexus.sdui.agent;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

/** Durable admission precedes physical effects. Unfinished records never authorize replay. */
@Repository
@RequiredArgsConstructor
public class AgentOperationStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public record Stored(String name, Map<String, Object> arguments, Map<String, Object> result) { }

    public Stored find(String owner, String value, boolean byRequest) {
        List<Stored> rows = jdbc.query("SELECT operation_name, arguments, result FROM agent_presentation_operation WHERE owner_id=? AND "
                        + (byRequest ? "request_id" : "id") + "=?",
                (rs, row) -> new Stored(rs.getString(1), read(rs.getString(2)), read(rs.getString(3))), owner, value);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public boolean reserve(String id, String owner, String request, String name, Map<String, Object> arguments,
                           Map<String, Object> recovery) {
        return jdbc.update("""
                INSERT INTO agent_presentation_operation(id, owner_id, request_id, operation_name, arguments, result)
                VALUES (?, ?, ?, ?, ?::jsonb, ?::jsonb) ON CONFLICT DO NOTHING
                """, id, owner, request, name, json(arguments), json(recovery)) == 1;
    }

    public void finish(String id, Map<String, Object> result) {
        jdbc.update("UPDATE agent_presentation_operation SET result=?::jsonb, finished_at=now() WHERE id=?", json(result), id);
    }

    public boolean same(Map<String, Object> left, Map<String, Object> right) {
        return mapper.valueToTree(left).equals(mapper.valueToTree(right));
    }

    private String json(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalArgumentException("操作记录无法序列化", e); }
    }

    private Map<String, Object> read(String value) {
        try { return mapper.readValue(value, new TypeReference<>() { }); }
        catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException("操作记录损坏", e); }
    }
}
