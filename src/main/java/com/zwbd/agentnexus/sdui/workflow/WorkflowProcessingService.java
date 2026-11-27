package com.zwbd.agentnexus.sdui.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;

@Service
@RequiredArgsConstructor
public class WorkflowProcessingService {
    private final WorkflowProcessingStore store;
    private final WorkflowV2Protocol protocol;
    private final ObjectMapper mapper;
    private final SecureRandom random = new SecureRandom();

    public Object save(String id,int expected,String name,JsonNode input,JsonNode output,boolean retrySafe,boolean enabled) {
        boundedJson(input);boundedJson(output);protocol.processingSchema(input);protocol.processingSchema(output);
        return store.saveProcessor(id,expected,name,input,output,retrySafe,enabled);
    }
    public Object issue(String processor,int revision,String name,int days) {
        var p=store.processor(processor,revision);
        if(!p.enabled() || p.revision()!=revision) throw new OperationFailure("processor_revision_conflict",409,"处理器停用或修订已变化",null);
        if(days<1 || days>365) throw new IllegalArgumentException("有效期1至365天");
        byte[] bytes=new byte[32];random.nextBytes(bytes);
        String secret="wfp_"+Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String id=UUID.randomUUID().toString();Instant expires=Instant.now().plusSeconds(days*86400L);
        store.addWorker(id,processor,revision,name,hash(secret),expires);
        return Map.of("workerId",id,"processorId",processor,"revision",revision,"credential",secret,"expiresAt",expires.toString(),
                "credentialReturnedOnce",true,"basePath","/api/v1/sdui/processing/worker","leaseSeconds",60);
    }
    public WorkflowProcessingStore.Worker worker(String secret) {
        if(secret==null || !secret.startsWith("wfp_") || secret.length()>100) throw new OperationFailure("invalid_worker_credential",401,"执行端凭据无效",null);
        return store.authenticate(hash(secret));
    }
    public WorkflowProcessingStore.Worker managedWorker(String id) {
        // Management credentials may act as a registered worker during MCP debugging, within the same owner.
        return store.managedWorker(id,GlobalContext.getUserId());
    }
    public Object claim(WorkflowProcessingStore.Worker worker,String instance) {
        if(instance==null || instance.isBlank() || instance.length()>64) throw new IllegalArgumentException("instanceId必须为1至64字符，每次执行程序启动时生成新值");
        var task=store.claim(worker,hash(instance).substring(0,16));
        if(task==null) return Map.of("available",false,"pollAfterMs",1000);
        return Map.of("available",true,"taskId",task.id(),"runId",task.run(),"processorId",worker.processor(),"processorRevision",task.revision(),
                "input",task.input(),"outputSchema",task.outputSchema(),"leaseToken",task.lease(),"leaseSeconds",60,"expiresAt",task.expires().toString());
    }
    public Object renew(WorkflowProcessingStore.Worker worker,String task,String lease) {
        store.renew(worker,task,lease);return Map.of("taskId",task,"renewed",true,"leaseSeconds",60);
    }
    @Transactional
    public Object complete(WorkflowProcessingStore.Worker worker,String id,String lease,JsonNode output,String error) {
        var task=store.lockTask(id,worker.owner());
        if(lease==null || !Objects.equals(worker.id(),task.worker()) || !Objects.equals(lease,task.lease()))
            throw new OperationFailure("lease_invalid",409,"任务不属于当前执行端租约",null);
        error=error==null?"":error;
        if(error.length()>500) throw new IllegalArgumentException("错误说明最长500字符");
        if(!error.isEmpty() && output!=null && !output.isNull()) throw new IllegalArgumentException("失败结果不能同时提供output");
        JsonNode result=output==null?mapper.nullNode():output;
        if(task.state().equals("completed") || task.state().equals("failed")) {
            if(!result.equals(task.output()) || !error.equals(task.reason())) throw new OperationFailure("result_conflict",409,"任务已提交不同结果",null);
            return Map.of("taskId",id,"accepted",true,"duplicate",true);
        }
        if(!store.validLease(task,worker,lease)) throw new OperationFailure("lease_invalid",409,"任务已取消、过期或租约失效",null);
        if(error.isEmpty()) {boundedJson(result);protocol.input(result,task.outputSchema());}
        store.complete(task,result,error);
        return Map.of("taskId",id,"accepted",true,"duplicate",false,"nextAction","平台将检查运行和设备条件后继续原流程");
    }
    public Object task(String id) {
        var task=store.task(id,GlobalContext.getUserId());
        return Map.of("taskId",id,"runId",task.run(),"workflowId",task.workflow(),"state",task.state(),"input",task.input(),"output",task.output(),"reason",task.reason(),"expiresAt",task.expires().toString());
    }
    public void boundedJson(JsonNode value) {
        if(value.toString().getBytes(StandardCharsets.UTF_8).length>64*1024) throw new IllegalArgumentException("外部处理输入输出最多64KiB，仅传JSON内容，不传运行内音频对象");
    }
    private static String hash(String value) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e) {throw new IllegalStateException(e);}
    }
}
