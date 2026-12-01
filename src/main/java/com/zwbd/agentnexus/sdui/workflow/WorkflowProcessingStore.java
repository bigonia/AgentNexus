package com.zwbd.agentnexus.sdui.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

@Repository
@RequiredArgsConstructor
public class WorkflowProcessingStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    public record Processor(String id,int revision,String name,JsonNode inputSchema,JsonNode outputSchema,boolean retrySafe,boolean enabled) { }
    public record Worker(String id,String owner,String processor,int revision) { }
    public record Task(String id,String owner,String run,String workflow,int traceIndex,int revision,JsonNode input,JsonNode outputSchema,
                       String state,JsonNode output,String reason,String worker,String lease,Instant expires) { }
    public record Checkpoint(String run,String owner,String workflow,String task,JsonNode snapshot,boolean manual,Instant expires) { }

    public JsonNode read(String value) {
        if(value==null) return mapper.nullNode();
        try {return mapper.readTree(value);} catch(java.io.IOException e) {throw new IllegalStateException(e);}
    }
    public Processor processor(String id) {
        return jdbc.query("SELECT * FROM sdui_workflow_processor WHERE user_id=? AND id=?",(rs,row) -> new Processor(rs.getString("id"),rs.getInt("revision"),rs.getString("name"),read(rs.getString("input_schema")),read(rs.getString("output_schema")),rs.getBoolean("retry_safe"),rs.getBoolean("enabled")),GlobalContext.getUserId(),id)
                .stream().findFirst().orElseThrow(() -> new OperationFailure("processor_not_found",404,"处理器不存在",null));
    }
    public List<Map<String,Object>> processors() {
        return jdbc.query("""
                SELECT p.*, (SELECT count(*) FROM sdui_workflow_worker w WHERE w.user_id=p.user_id AND w.processor_id=p.id
                AND w.processor_revision=p.revision AND w.revoked_at IS NULL AND w.expires_at>now() AND w.last_seen_at>now()-interval '90 seconds') AS online_workers
                FROM sdui_workflow_processor p WHERE p.user_id=? ORDER BY p.id
                """,(rs,row) -> Map.of("processorId",rs.getString("id"),"revision",rs.getInt("revision"),"name",rs.getString("name"),
                "inputSchema",read(rs.getString("input_schema")),"outputSchema",read(rs.getString("output_schema")),"retrySafe",rs.getBoolean("retry_safe"),"enabled",rs.getBoolean("enabled"),"onlineWorkers",rs.getInt("online_workers")),GlobalContext.getUserId());
    }
    @Transactional
    public Processor saveProcessor(String id,int expected,String name,JsonNode input,JsonNode output,boolean retrySafe,boolean enabled) {
        int changed=expected==0?jdbc.update("INSERT INTO sdui_workflow_processor(id,user_id,name,input_schema,output_schema,retry_safe,enabled) VALUES (?,?,?,?::jsonb,?::jsonb,?,?) ON CONFLICT DO NOTHING",id,GlobalContext.getUserId(),name,input.toString(),output.toString(),retrySafe,enabled)
                :jdbc.update("UPDATE sdui_workflow_processor SET revision=revision+1,name=?,input_schema=?::jsonb,output_schema=?::jsonb,retry_safe=?,enabled=?,updated_at=now() WHERE user_id=? AND id=? AND revision=?",name,input.toString(),output.toString(),retrySafe,enabled,GlobalContext.getUserId(),id,expected);
        if(changed!=1) throw new OperationFailure("revision_conflict",409,"处理器修订已变化",null);
        jdbc.update("INSERT INTO sdui_workflow_processor_revision(user_id,processor_id,revision,name,input_schema,output_schema,retry_safe) SELECT user_id,id,revision,name,input_schema,output_schema,retry_safe FROM sdui_workflow_processor WHERE user_id=? AND id=?",GlobalContext.getUserId(),id);
        return processor(id);
    }
    public Processor processor(String id,int revision) {
        return jdbc.query("SELECT r.*,p.enabled FROM sdui_workflow_processor_revision r JOIN sdui_workflow_processor p ON p.user_id=r.user_id AND p.id=r.processor_id WHERE r.user_id=? AND r.processor_id=? AND r.revision=?",
                (rs,row) -> new Processor(id,revision,rs.getString("name"),read(rs.getString("input_schema")),read(rs.getString("output_schema")),rs.getBoolean("retry_safe"),rs.getBoolean("enabled")),GlobalContext.getUserId(),id,revision)
                .stream().findFirst().orElseThrow(() -> new OperationFailure("processor_revision_not_found",404,"处理器修订不存在",null));
    }
    public void addWorker(String id,String processor,int revision,String name,String hash,Instant expires) {
        jdbc.update("INSERT INTO sdui_workflow_worker(id,user_id,processor_id,processor_revision,name,token_hash,expires_at) VALUES (?,?,?,?,?,?,?)",id,GlobalContext.getUserId(),processor,revision,name,hash,Timestamp.from(expires));
    }
    public Worker authenticate(String hash) {
        var worker=jdbc.query("""
                SELECT w.id,w.user_id,w.processor_id,w.processor_revision FROM sdui_workflow_worker w
                JOIN platform_user u ON u.id=w.user_id JOIN sdui_workflow_processor p ON p.user_id=w.user_id AND p.id=w.processor_id
                WHERE w.token_hash=? AND w.revoked_at IS NULL AND w.expires_at>now() AND u.enabled AND p.enabled
                """,(rs,row) -> new Worker(rs.getString(1),rs.getString(2),rs.getString(3),rs.getInt(4)),hash).stream().findFirst()
                .orElseThrow(() -> new OperationFailure("invalid_worker_credential",401,"执行端凭据无效或处理器停用",null));
        jdbc.update("UPDATE sdui_workflow_worker SET last_seen_at=now() WHERE id=?",worker.id());return worker;
    }
    public Worker managedWorker(String id,String owner) {
        var rows=jdbc.query("""
                SELECT w.* FROM sdui_workflow_worker w JOIN sdui_workflow_processor p ON p.user_id=w.user_id AND p.id=w.processor_id
                JOIN platform_user u ON u.id=w.user_id WHERE w.id=? AND w.user_id=? AND w.revoked_at IS NULL AND w.expires_at>now() AND p.enabled AND u.enabled
                """,(rs,row) -> new Worker(rs.getString("id"),owner,rs.getString("processor_id"),rs.getInt("processor_revision")),id,owner);
        if(rows.isEmpty()) throw new OperationFailure("invalid_worker",403,"执行端不存在、停用或不属于当前用户",null);
        jdbc.update("UPDATE sdui_workflow_worker SET last_seen_at=now() WHERE id=?",id);return rows.get(0);
    }
    public List<Map<String,Object>> workers(String processor) {
        processor(processor);
        return jdbc.query("SELECT * FROM sdui_workflow_worker WHERE user_id=? AND processor_id=? ORDER BY name,id",(rs,row) -> {
            var item=new LinkedHashMap<String,Object>();item.put("workerId",rs.getString("id"));item.put("name",rs.getString("name"));item.put("revision",rs.getInt("processor_revision"));
            item.put("expiresAt",rs.getTimestamp("expires_at").toInstant().toString());item.put("revoked",rs.getTimestamp("revoked_at")!=null);
            item.put("lastSeenAt",rs.getTimestamp("last_seen_at")==null?null:rs.getTimestamp("last_seen_at").toInstant().toString());return item;
        },GlobalContext.getUserId(),processor);
    }
    public void revokeWorker(String id) {
        if(jdbc.update("UPDATE sdui_workflow_worker SET revoked_at=COALESCE(revoked_at,now()) WHERE id=? AND user_id=?",id,GlobalContext.getUserId())==0)
            throw new OperationFailure("not_found",404,"执行端不存在",null);
    }
    @Transactional
    public String suspend(String run,String workflow,int trace,Processor processor,JsonNode input,JsonNode snapshot,JsonNode result,int timeout) {
        String task=UUID.randomUUID().toString();String owner=GlobalContext.getUserId();Instant expires=Instant.now().plusSeconds(timeout);
        jdbc.update("""
                INSERT INTO sdui_workflow_task(id,user_id,run_id,workflow_id,trace_index,processor_id,processor_revision,input,output_schema,retry_safe,expires_at)
                VALUES (?,?,?,?,?,?,?,?::jsonb,?::jsonb,?,?)
                """,task,owner,run,workflow,trace,processor.id(),processor.revision(),input.toString(),processor.outputSchema().toString(),processor.retrySafe(),Timestamp.from(expires));
        jdbc.update("""
                INSERT INTO sdui_workflow_checkpoint(run_id,user_id,workflow_id,task_id,snapshot,expires_at) VALUES (?,?,?,?,?::jsonb,?)
                ON CONFLICT(run_id) DO UPDATE SET task_id=EXCLUDED.task_id,snapshot=EXCLUDED.snapshot,state='waiting',expires_at=EXCLUDED.expires_at,updated_at=now()
                """,run,owner,workflow,task,snapshot.toString(),Timestamp.from(expires));
        ((com.fasterxml.jackson.databind.node.ObjectNode)result).put("taskId",task);
        jdbc.update("UPDATE sdui_workflow_v2_run SET result=?::jsonb WHERE id=? AND user_id=?",result.toString(),run,owner);
        return task;
    }
    private Task taskRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Task(rs.getString("id"),rs.getString("user_id"),rs.getString("run_id"),rs.getString("workflow_id"),rs.getInt("trace_index"),rs.getInt("processor_revision"),read(rs.getString("input")),read(rs.getString("output_schema")),rs.getString("state"),read(rs.getString("output")),rs.getString("reason"),rs.getString("worker_id"),rs.getString("lease_token"),rs.getTimestamp("expires_at").toInstant());
    }

    /** 统一业务的处理器等待：在同一事务内建立任务与统一检查点，复用任务/执行端机制，不改动工作流 V2 检查点。 */
    @Transactional
    public String suspendApp(String userId, String runId, String installationId, String operation, String processorId,
                             int processorRevision, String stepId, int stepIndex, JsonNode input, JsonNode context, int timeoutSeconds) {
        var processor = processor(processorId, processorRevision);
        if (!processor.enabled()) throw new OperationFailure("processor_disabled", 409, "处理器已停用", null);
        String task = UUID.randomUUID().toString();
        Instant expires = Instant.now().plusSeconds(timeoutSeconds);
        jdbc.update("""
                INSERT INTO sdui_workflow_task(id,user_id,run_id,workflow_id,trace_index,processor_id,processor_revision,input,output_schema,retry_safe,expires_at,run_domain)
                VALUES (?,?,?,?,?,?,?,?::jsonb,?::jsonb,?,?,'app')
                """, task, userId, runId, "app:" + installationId, stepIndex, processor.id(), processor.revision(),
                input.toString(), processor.outputSchema().toString(), processor.retrySafe(), Timestamp.from(expires));
        jdbc.update("""
                INSERT INTO sdui_app_checkpoint(run_id,user_id,installation_id,operation,processor_id,processor_revision,step_id,step_index,context,task_id,state,deadline)
                VALUES (?,?,?,?,?,?,?,?,?::jsonb,?,'waiting',?)
                ON CONFLICT (run_id) DO UPDATE SET operation=EXCLUDED.operation,processor_id=EXCLUDED.processor_id,
                    processor_revision=EXCLUDED.processor_revision,step_id=EXCLUDED.step_id,step_index=EXCLUDED.step_index,
                    context=EXCLUDED.context,task_id=EXCLUDED.task_id,state='waiting',deadline=EXCLUDED.deadline,updated_at=now()
                """, runId, userId, installationId, operation, processorId, processorRevision, stepId, stepIndex,
                context.toString(), task, Timestamp.from(expires));
        return task;
    }
    public Task task(String id,String owner) {
        return jdbc.query("SELECT * FROM sdui_workflow_task WHERE id=? AND user_id=?",(rs,row) -> taskRow(rs),id,owner).stream().findFirst()
                .orElseThrow(() -> new OperationFailure("not_found",404,"任务不存在",null));
    }
    @Transactional
    public Task claim(Worker worker,String instancePrefix) {
        jdbc.queryForList("SELECT id FROM sdui_workflow_worker WHERE id=? FOR UPDATE",worker.id());
        var existing=jdbc.query("SELECT * FROM sdui_workflow_task WHERE worker_id=? AND run_domain='app' AND state='leased' AND lease_until>now() AND expires_at>now()",(rs,row) -> taskRow(rs),worker.id());
        if(!existing.isEmpty()) return existing.get(0).lease().startsWith(instancePrefix+"_")?existing.get(0):null;
        var ids=jdbc.queryForList("""
                SELECT t.id FROM sdui_workflow_task t
                JOIN sdui_app_checkpoint c ON c.task_id=t.id AND c.state='waiting'
                WHERE t.run_domain='app' AND t.user_id=? AND t.processor_id=? AND t.processor_revision=? AND t.state='pending' AND t.expires_at>now()
                ORDER BY t.created_at,t.id LIMIT 1 FOR UPDATE OF t SKIP LOCKED
                """,String.class,worker.owner(),worker.processor(),worker.revision());
        if(ids.isEmpty()) return null;
        String id=ids.get(0);jdbc.update("UPDATE sdui_workflow_task SET state='leased',worker_id=?,lease_token=?,lease_until=LEAST(expires_at,now()+interval '60 seconds'),attempts=attempts+1,updated_at=now() WHERE id=?",worker.id(),instancePrefix+"_"+UUID.randomUUID().toString(),id);
        return task(id,worker.owner());
    }
    @Transactional
    public Task lockTask(String id,String owner) {
        jdbc.queryForList("SELECT id FROM sdui_workflow_task WHERE id=? AND user_id=? FOR UPDATE",id,owner);return task(id,owner);
    }
    public void renew(Worker worker,String id,String lease) {
        if(jdbc.update("UPDATE sdui_workflow_task SET lease_until=LEAST(expires_at,now()+interval '60 seconds'),updated_at=now() WHERE id=? AND user_id=? AND worker_id=? AND lease_token=? AND run_domain='app' AND state='leased' AND lease_until>now() AND expires_at>now()",id,worker.owner(),worker.id(),lease)==0)
            throw new OperationFailure("lease_invalid",409,"任务租约已失效",null);
    }
    public boolean validLease(Task task,Worker worker,String lease) {
        return jdbc.queryForObject("SELECT count(*) FROM sdui_workflow_task WHERE id=? AND user_id=? AND worker_id=? AND lease_token=? AND run_domain='app' AND state='leased' AND lease_until>now() AND expires_at>now()",Integer.class,task.id(),worker.owner(),worker.id(),lease)>0;
    }
    public void complete(Task task,JsonNode output,String error) {
        jdbc.update("UPDATE sdui_workflow_task SET state=?,output=?::jsonb,reason=?,updated_at=now() WHERE id=?",error.isEmpty()?"completed":"failed",output.toString(),error,task.id());
        jdbc.update("UPDATE sdui_app_checkpoint SET state='ready',updated_at=now() WHERE task_id=? AND state='waiting'",task.id());
    }
    public boolean waiting(String workflow) {
        return jdbc.queryForObject("SELECT count(*) FROM sdui_workflow_checkpoint WHERE user_id=? AND workflow_id=? AND state IN ('waiting','ready','resuming')",Integer.class,GlobalContext.getUserId(),workflow)>0;
    }
    public List<Checkpoint> ready() {
        return jdbc.query("SELECT * FROM sdui_workflow_checkpoint WHERE state='ready' ORDER BY updated_at LIMIT 64",(rs,row) -> new Checkpoint(rs.getString("run_id"),rs.getString("user_id"),rs.getString("workflow_id"),rs.getString("task_id"),read(rs.getString("snapshot")),rs.getBoolean("manual_resume"),rs.getTimestamp("expires_at").toInstant()));
    }
    public boolean beginResume(String run) {
        return jdbc.update("UPDATE sdui_workflow_checkpoint SET state='resuming',updated_at=now() WHERE run_id=? AND state='ready'",run)==1;
    }
    public void finish(String run) {jdbc.update("UPDATE sdui_workflow_checkpoint SET state='finished',updated_at=now() WHERE run_id=? AND state='resuming'",run);}
    public void requireManual(String workflow) {jdbc.update("UPDATE sdui_workflow_checkpoint SET manual_resume=true WHERE user_id=? AND workflow_id=? AND state IN ('waiting','ready')",GlobalContext.getUserId(),workflow);}
    public void allowResume(String run) {
        if(jdbc.update("UPDATE sdui_workflow_checkpoint SET manual_resume=false,snapshot=jsonb_set(snapshot,'{allowContextChange}','true'::jsonb) WHERE run_id=? AND user_id=? AND state='ready'",run,GlobalContext.getUserId())==0)
            throw new OperationFailure("not_ready",409,"运行尚无可继续的处理结果",null);
    }
    public void blocked(String run,String reason) {
        jdbc.update("UPDATE sdui_workflow_checkpoint SET updated_at=now() WHERE run_id=? AND state='ready'",run);
        jdbc.update("UPDATE sdui_workflow_v2_run SET result=result || jsonb_build_object('state','result_ready','reason',?::text,'finished',false) WHERE id=? AND result->>'finished'='false' AND EXISTS (SELECT 1 FROM sdui_workflow_checkpoint c WHERE c.run_id=sdui_workflow_v2_run.id AND c.state='ready')",reason,run);
    }
    @Transactional
    public void cancel(String workflow,String run,String reason) {
        var ids=jdbc.queryForList("SELECT run_id FROM sdui_workflow_checkpoint WHERE user_id=? AND (?='' OR workflow_id=?) AND (?='' OR run_id=?) AND state IN ('waiting','ready')",String.class,GlobalContext.getUserId(),workflow,workflow,run,run);
        for(String id:ids) {
            jdbc.update("UPDATE sdui_workflow_task SET state='cancelled',reason=? WHERE run_id=? AND state IN ('pending','leased')",reason,id);
            jdbc.update("UPDATE sdui_workflow_checkpoint SET state='cancelled' WHERE run_id=?",id);
            jdbc.update("UPDATE sdui_workflow_v2_run SET result=result || jsonb_build_object('state','cancelled','reason',?::text,'finished',true,'cancelRequested',true) WHERE id=?",reason,id);
        }
    }
    @Transactional
    public void cancelClient(String client) {
        var ids=jdbc.queryForList("SELECT run_id FROM sdui_workflow_checkpoint WHERE snapshot->>'client'=? AND state IN ('waiting','ready')",String.class,client);
        for(String id:ids) {
            jdbc.update("UPDATE sdui_workflow_task SET state='cancelled',reason='调用凭据已撤销' WHERE run_id=? AND state IN ('pending','leased')",id);
            jdbc.update("UPDATE sdui_workflow_checkpoint SET state='cancelled' WHERE run_id=?",id);
            jdbc.update("UPDATE sdui_workflow_v2_run SET result=result || jsonb_build_object('state','cancelled','finished',true,'reason','调用凭据已撤销') WHERE id=?",id);
        }
    }
    @Transactional
    public void cancelDevice(String device) {
        var ids=jdbc.queryForList("SELECT run_id FROM sdui_workflow_checkpoint c WHERE c.state IN ('waiting','ready') AND EXISTS (SELECT 1 FROM jsonb_each_text(c.snapshot->'definition'->'devices') d WHERE d.value=?)",String.class,device);
        for(String id:ids) {
            jdbc.update("UPDATE sdui_workflow_task SET state='cancelled',reason='设备已解绑' WHERE run_id=? AND state IN ('pending','leased')",id);
            jdbc.update("UPDATE sdui_workflow_checkpoint SET state='cancelled' WHERE run_id=?",id);
            jdbc.update("UPDATE sdui_workflow_v2_run SET result=result || jsonb_build_object('state','cancelled','finished',true,'reason','设备已解绑') WHERE id=?",id);
        }
    }
    @Transactional
    public void maintain() {
        jdbc.update("UPDATE sdui_workflow_task SET state='pending',worker_id=NULL,lease_token=NULL,lease_until=NULL,updated_at=now() WHERE state='leased' AND lease_until<now() AND expires_at>now() AND retry_safe AND attempts<3");
        jdbc.update("UPDATE sdui_workflow_task SET state='unknown',reason='执行端租约失效，外部效果未知，未自动重放',updated_at=now() WHERE state='leased' AND lease_until<now()");
        jdbc.update("UPDATE sdui_workflow_task SET state='expired',reason='外部处理等待超时',updated_at=now() WHERE state IN ('pending','leased') AND expires_at<=now()");
        jdbc.update("UPDATE sdui_workflow_checkpoint c SET state='ready',updated_at=now() FROM sdui_workflow_task t WHERE t.id=c.task_id AND c.state='waiting' AND t.state IN ('unknown','expired','failed')");
        jdbc.update("UPDATE sdui_app_checkpoint c SET state='ready',updated_at=now() FROM sdui_workflow_task t WHERE t.id=c.task_id AND c.state='waiting' AND t.state IN ('unknown','expired','failed','cancelled')");
        jdbc.update("""
                UPDATE sdui_workflow_v2_run r SET result=result || '{"state":"expired","finished":true,"reason":"处理结果未在有效期内继续"}'::jsonb
                FROM sdui_workflow_checkpoint c WHERE c.run_id=r.id AND c.state='ready' AND c.expires_at<now()
                """);
        jdbc.update("UPDATE sdui_workflow_checkpoint SET state='expired' WHERE state='ready' AND expires_at<now()");
    }
}
