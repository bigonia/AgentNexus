package com.zwbd.agentnexus.sdui.workflow;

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

@Repository
@RequiredArgsConstructor
public class InteractionStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    public record Entry(String id, String device, int revision, JsonNode definition, String target,
                        boolean enabled, boolean defaultApp, int order, int settingsRevision, JsonNode input) { }

    public List<Entry> entries(String device) {
        return jdbc.query("SELECT workflow_id,device_id,revision,definition,target_device_id,enabled,is_default,sort_order,settings_revision,input FROM sdui_interaction_entry WHERE user_id=? AND device_id=? ORDER BY is_default DESC,sort_order,workflow_id",
                (rs, row) -> new Entry(rs.getString(1), rs.getString(2), rs.getInt(3), read(rs.getString(4)), rs.getString(5),rs.getBoolean(6),rs.getBoolean(7),rs.getInt(8),rs.getInt(9),read(rs.getString(10))), GlobalContext.getUserId(), device);
    }

    @Transactional
    public void configure(WorkflowV2Store.Definition definition, String device, String target, Map<String,Object> input) {
        lockOwner();
        jdbc.update("INSERT INTO sdui_interaction_entry(user_id,workflow_id,device_id,revision,definition,target_device_id,input) VALUES (?,?,?,?,?::jsonb,?,?::jsonb) ON CONFLICT(user_id,workflow_id,device_id) DO UPDATE SET revision=EXCLUDED.revision,definition=EXCLUDED.definition,target_device_id=EXCLUDED.target_device_id,input=EXCLUDED.input,settings_revision=sdui_interaction_entry.settings_revision+1",
                GlobalContext.getUserId(), definition.id(), device, definition.revision(), definition.definition().toString(), target,mapper.valueToTree(input).toString());
    }

    @Transactional
    public void settings(String id,String device,int expected,boolean enabled,boolean defaultApp,int order) {
        lockOwner();
        var entry=entries(device).stream().filter(e -> e.id().equals(id)).findFirst()
                .orElseThrow(() -> new OperationFailure("not_found",404,"应用入口不存在",null));
        if(entry.settingsRevision()!=expected) throw new OperationFailure("revision_conflict",409,"入口设置已变化，请重新读取",null);
        if(defaultApp && !enabled) throw new OperationFailure("invalid_arguments",400,"默认应用必须启用",null);
        if(defaultApp) jdbc.update("UPDATE sdui_interaction_entry SET is_default=false,settings_revision=settings_revision+1 WHERE user_id=? AND device_id=? AND is_default AND workflow_id<>?",GlobalContext.getUserId(),device,id);
        jdbc.update("UPDATE sdui_interaction_entry SET enabled=?,is_default=?,sort_order=?,settings_revision=settings_revision+1 WHERE user_id=? AND workflow_id=? AND device_id=?",enabled,defaultApp,order,GlobalContext.getUserId(),id,device);
    }

    private void lockOwner() { jdbc.queryForList("SELECT id FROM platform_user WHERE id=? FOR UPDATE",GlobalContext.getUserId()); }

    public void remove(String id, String device) {
        jdbc.update("DELETE FROM sdui_interaction_entry WHERE user_id=? AND workflow_id=? AND device_id=?", GlobalContext.getUserId(), id, device);
    }

    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void forget(String device) {
        jdbc.update("DELETE FROM sdui_interaction_entry WHERE device_id=?",device);
        jdbc.update("UPDATE sdui_interaction_entry SET target_device_id=NULL,settings_revision=settings_revision+1 WHERE target_device_id=?",device);
    }

    public void rememberTarget(String id, String device, String target) {
        jdbc.update("UPDATE sdui_interaction_entry SET target_device_id=?,settings_revision=settings_revision+1 WHERE user_id=? AND workflow_id=? AND device_id=? AND target_device_id IS DISTINCT FROM ?", target, GlobalContext.getUserId(), id, device,target);
    }

    public void updateInput(String id,String device,JsonNode definition,Map<String,Object> input) {
        jdbc.update("UPDATE sdui_interaction_entry SET input=?::jsonb,settings_revision=settings_revision+1 WHERE user_id=? AND workflow_id=? AND device_id=? AND definition=?::jsonb AND input IS DISTINCT FROM ?::jsonb",
                mapper.valueToTree(input).toString(),GlobalContext.getUserId(),id,device,definition.toString(),mapper.valueToTree(input).toString());
    }

    public Map<String,Object> definitions(int offset) {
        int total=jdbc.queryForObject("SELECT count(*) FROM sdui_workflow_v2 WHERE user_id=? AND jsonb_exists(definition,'handlers')",Integer.class,GlobalContext.getUserId());
        if(offset<0 || offset>total) throw new OperationFailure("invalid_arguments",400,"offset超出范围",null);
        var rows=jdbc.query("SELECT id,revision,definition->>'name' FROM sdui_workflow_v2 WHERE user_id=? AND jsonb_exists(definition,'handlers') ORDER BY updated_at DESC,id LIMIT 8 OFFSET ?",
                (rs,row) -> Map.<String,Object>of("workflowId",rs.getString(1),"revision",rs.getInt(2),"name",rs.getString(3)),GlobalContext.getUserId(),offset);
        var result=new java.util.LinkedHashMap<String,Object>();
        result.put("definitions",rows); result.put("total",total);
        if(offset+rows.size()<total) result.put("nextOffset",offset+rows.size());
        return result;
    }

    public boolean referenced(String id) {
        return jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM sdui_interaction_entry WHERE user_id=? AND workflow_id=?)",Boolean.class,GlobalContext.getUserId(),id);
    }

    @Transactional
    public void deleteDefinition(String id) {
        lockOwner();
        if(referenced(id)) throw new OperationFailure("definition_in_use",409,"请先移除引用该定义的设备入口",null);
        if(jdbc.update("DELETE FROM sdui_workflow_v2 WHERE id=? AND user_id=? AND jsonb_exists(definition,'handlers')",id,GlobalContext.getUserId())!=1)
            throw new OperationFailure("not_found",404,"互动定义不存在",null);
    }

    public JsonNode findRequest(String request) {
        return jdbc.query("SELECT jsonb_build_object('request',request,'result',result) FROM sdui_interaction_request WHERE user_id=? AND request_id=?",
                (rs, row) -> read(rs.getString(1)), GlobalContext.getUserId(), request).stream().findFirst().orElse(null);
    }

    public boolean create(String id, String requestId, Object request, Object result) {
        return jdbc.update("INSERT INTO sdui_interaction_request(id,user_id,request_id,request,result) VALUES (?,?,?,?::jsonb,?::jsonb) ON CONFLICT(user_id,request_id) DO NOTHING",
                id, GlobalContext.getUserId(), requestId, mapper.valueToTree(request).toString(), mapper.valueToTree(result).toString()) == 1;
    }

    public void update(String id, Object result) {
        jdbc.update("UPDATE sdui_interaction_request SET result=?::jsonb,updated_at=now() WHERE id=? AND user_id=?", mapper.valueToTree(result).toString(), id, GlobalContext.getUserId());
    }

    public JsonNode result(String id) {
        return jdbc.query("SELECT result FROM sdui_interaction_request WHERE user_id=? AND id=?",
                (rs, row) -> read(rs.getString(1)), GlobalContext.getUserId(), id).stream().findFirst()
                .orElseThrow(() -> new OperationFailure("not_found", 404, "互动不存在", null));
    }

    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void interrupted() {
        jdbc.update("UPDATE sdui_interaction_request SET result=result || '{\"state\":\"unknown\",\"finished\":true,\"reason\":\"服务重启，临时互动已结束，未重放\"}'::jsonb WHERE result->>'finished'='false'");
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=60_000,initialDelay=60_000)
    public void sweepTransientAudio() {
        jdbc.update("DELETE FROM sdui_artifact WHERE type='audio/recording' AND left(capture_session_id,3)='ix_' AND created_at < now()-interval '10 minutes'");
    }

    private JsonNode read(String json) {
        try { return mapper.readTree(json); }
        catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }
}
