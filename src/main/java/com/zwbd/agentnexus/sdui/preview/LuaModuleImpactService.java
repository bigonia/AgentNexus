package com.zwbd.agentnexus.sdui.preview;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zwbd.agentnexus.common.web.GlobalContext;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.TreeMap;

/** Structural and known-reference impact only; never claims equivalent Lua behavior. */
@Service
@RequiredArgsConstructor
public class LuaModuleImpactService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public ObjectNode describe(String device, JsonNode baseline, JsonNode manifest) {
        var previous = new HashMap<String, JsonNode>();
        baseline.path("pages").forEach(p -> previous.put(p.path("type").asText(), p));
        var result = mapper.createObjectNode();
        var added = result.putArray("added"); var removed = result.putArray("removed");
        var changed = result.putArray("fieldsChanged"); var references = result.putArray("knownReferences");
        for (var section : manifest.path("sections")) {
            String type = section.path("type").asText();
            JsonNode before = previous.remove(type);
            if (before == null) added.add(type);
            else if (!fields(before.path("fields"), true).equals(fields(section.path("fields"), false))) changed.add(type);
            collectReferences(type, device, references);
        }
        previous.keySet().stream().sorted().forEach(type -> { removed.add(type); collectReferences(type, device, references); });
        result.put("behaviorPreservation", "同名类型与字段不证明原Lua行为已保留，请对照完整源码及样例");
        result.put("referenceScope", "当前用户保存的工作流及目标设备互动入口；动态计算的类型引用无法静态穷举");
        return result;
    }

    private ObjectNode fields(JsonNode values, boolean baseline) {
        var canonical = new TreeMap<String, JsonNode>();
        for (var field : values) {
            var value = mapper.createObjectNode().put("kind", field.path(baseline ? "type" : "kind").asText())
                    .put("required", field.path("required").asBoolean());
            for (String name : new String[]{"min", "max", "max_bytes"}) {
                JsonNode bound = field.path(baseline && name.equals("max_bytes") ? "maxBytes" : name);
                if (bound.isNumber()) value.set(name, bound);
            }
            canonical.put(field.path("name").asText(), value);
        }
        return mapper.valueToTree(canonical);
    }

    private void collectReferences(String type, String device, com.fasterxml.jackson.databind.node.ArrayNode target) {
        var owner = GlobalContext.getUserId();
        jdbc.query("""
                SELECT id FROM sdui_workflow_v2 WHERE user_id=? AND
                jsonb_path_exists(definition, '$.** ? (@ == $section)', jsonb_build_object('section',CAST(? AS text))) LIMIT 32
                """, (rs, row) -> rs.getString(1), owner, type).forEach(id -> target.addObject()
                .put("kind", "workflow").put("id", id).put("sectionType", type));
        jdbc.query("""
                SELECT workflow_id FROM sdui_interaction_entry WHERE user_id=? AND device_id=? AND
                jsonb_path_exists(definition, '$.** ? (@ == $section)', jsonb_build_object('section',CAST(? AS text))) LIMIT 32
                """, (rs, row) -> rs.getString(1), owner, device, type).forEach(id -> target.addObject()
                .put("kind", "interaction_entry").put("id", id).put("sectionType", type));
    }
}
