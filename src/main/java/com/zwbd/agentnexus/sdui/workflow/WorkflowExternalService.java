package com.zwbd.agentnexus.sdui.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Scoped HTTP invocation credentials are separate from the Agent's management credential. */
@Service
@RequiredArgsConstructor
public class WorkflowExternalService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final WorkflowAppStore apps;
    private final WorkflowV2Runtime runtime;
    private final SecureRandom random = new SecureRandom();
    private record Grant(String owner,String workflow,int revision,JsonNode operations) { }

    @Transactional
    public Object issue(String id,int revision,List<String> operations,int days) {
        var app=apps.find(id);
        if(app==null || !app.enabled()) throw new OperationFailure("app_disabled",409,"应用未安装或已停用",null);
        if(app.workflowRevision()!=revision) throw new OperationFailure("revision_conflict",409,"部署修订已变化",null);
        if(days<1 || days>365) throw new OperationFailure("invalid_expiry",422,"有效期必须为1至365天",null);
        if(operations.isEmpty() || operations.size()>16 || operations.stream().distinct().count()!=operations.size()
                || operations.stream().anyMatch(name -> !WorkflowV2Runtime.exported(app.definition(),name)))
            throw new OperationFailure("invalid_scope",422,"凭据只能授权不重复的已导出操作",null);
        byte[] bytes=new byte[32];random.nextBytes(bytes);
        String token="wfx_"+Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String grant=UUID.randomUUID().toString();Instant expires=Instant.now().plusSeconds(days*86400L);
        jdbc.update("INSERT INTO sdui_workflow_external_grant(id,workflow_id,user_id,workflow_revision,token_hash,operations,expires_at) VALUES (?,?,?,?,?,?::jsonb,?)",
                grant,id,GlobalContext.getUserId(),revision,hash(token),mapper.valueToTree(operations).toString(),Timestamp.from(expires));
        return Map.of("grantId",grant,"workflowId",id,"revision",revision,"operations",operations,"credential",token,
                "expiresAt",expires.toString(),"credentialReturnedOnce",true,
                "invokePath","/api/v1/sdui/apps/"+id+"/operations/{operation}/invoke",
                "queryPath","/api/v1/sdui/apps/"+id+"/runs/{runId}/query");
    }

    public Object list(String id) {
        if(apps.find(id)==null) throw new OperationFailure("not_found",404,"应用未安装",null);
        return jdbc.query("SELECT id,workflow_revision,operations,created_at,expires_at,revoked_at FROM sdui_workflow_external_grant WHERE user_id=? AND workflow_id=? ORDER BY created_at DESC LIMIT 100",
                (rs,row) -> {
                    var item=new java.util.LinkedHashMap<String,Object>();
                    item.put("grantId",rs.getString(1));item.put("revision",rs.getInt(2));item.put("operations",read(rs.getString(3)));
                    item.put("createdAt",rs.getTimestamp(4).toInstant().toString());item.put("expiresAt",rs.getTimestamp(5).toInstant().toString());
                    item.put("revokedAt",rs.getTimestamp(6)==null?null:rs.getTimestamp(6).toInstant().toString());return item;
                },GlobalContext.getUserId(),id);
    }

    public Object revoke(String id,String grant) {
        int changed=jdbc.update("UPDATE sdui_workflow_external_grant SET revoked_at=COALESCE(revoked_at,now()) WHERE user_id=? AND workflow_id=? AND id=?",
                GlobalContext.getUserId(),id,grant);
        if(changed==0) throw new OperationFailure("not_found",404,"凭据不存在",null);
        return Map.of("grantId",grant,"revoked",true);
    }

    private Grant resolve(String id,String token) {
        if(token==null || !token.startsWith("wfx_") || token.length()>100) throw new OperationFailure("invalid_credential",401,"外部调用凭据无效",null);
        return jdbc.query("""
                SELECT g.user_id,g.workflow_id,g.workflow_revision,g.operations
                FROM sdui_workflow_external_grant g
                JOIN sdui_workflow_app a ON a.workflow_id=g.workflow_id AND a.user_id=g.user_id
                JOIN platform_user u ON u.id=g.user_id
                WHERE g.token_hash=? AND g.workflow_id=? AND g.revoked_at IS NULL AND g.expires_at>now()
                AND a.enabled AND u.enabled AND a.workflow_revision=g.workflow_revision
                """,(rs,row) -> new Grant(rs.getString(1),rs.getString(2),rs.getInt(3),read(rs.getString(4))),hash(token),id)
                .stream().findFirst().orElseThrow(() -> new OperationFailure("invalid_credential",401,"凭据无效、过期、部署停用或修订已变化",null));
    }

    private boolean allows(Grant grant,String operation) {
        for(var name:grant.operations()) if(name.asText().equals(operation)) return true;
        return false;
    }

    public Object invoke(String id,String operation,String token,String requestId,Integer revision,JsonNode input) {
        var grant=resolve(id,token);
        if(!allows(grant,operation)) throw new OperationFailure("operation_forbidden",403,"凭据未授权此操作",null);
        if(requestId==null || requestId.isBlank() || requestId.length()>120 || input==null || !input.isObject())
            throw new OperationFailure("invalid_input",422,"requestId 必须为1至120字符，input 必须为对象",null);
        if(revision==null || revision!=grant.revision()) throw new OperationFailure("revision_conflict",409,"必须指定凭据绑定的部署修订",null);
        return runtime.externalInvoke(grant.owner(),id,revision,operation,requestId,input);
    }

    public JsonNode query(String id,String runId,String token) {
        var grant=resolve(id,token);
        var run=runtime.externalRun(grant.owner(),runId);
        if(!id.equals(run.path("workflowId").asText()) || !allows(grant,run.path("entrypoint").path("operation").asText()))
            throw new OperationFailure("not_found",404,"运行不存在或不属于此凭据的操作",null);
        return run;
    }

    private JsonNode read(String value) {
        try {return mapper.readTree(value);} catch(java.io.IOException e) {throw new IllegalStateException(e);}
    }
    private static String hash(String value) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e) {throw new IllegalStateException(e);}
    }
}
