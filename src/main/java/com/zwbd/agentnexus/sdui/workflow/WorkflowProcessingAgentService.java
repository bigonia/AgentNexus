package com.zwbd.agentnexus.sdui.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.agent.AgentInputValidator;
import com.zwbd.agentnexus.sdui.agent.AgentToolTransport;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class WorkflowProcessingAgentService {
    private final WorkflowProcessingStore store;
    private final WorkflowProcessingService service;
    private final ObjectMapper mapper;
    private static Map<String,Object> id() {return Map.of("type","string","minLength",1,"maxLength",64);}
    private static Map<String,Object> tool(String name,String description,Map<String,Object> schema,boolean readOnly) {
        return Map.of("name",name,"description",description,"inputSchema",schema,"outputSchema",AgentToolTransport.outputSchema(),"annotations",Map.of("readOnlyHint",readOnly,"destructiveHint",!readOnly,"openWorldHint",false));
    }
    public List<Map<String,Object>> authoringTools() {
        return List.of(
                tool("processor_get_contract","读取自定义处理器与主动领取任务的开发契约，无需公网地址。",WorkflowV2Actions.object(Map.of()),true),
                tool("processor_get","读取处理器当前或指定历史修订的输入输出契约。",WorkflowV2Actions.object(Map.of("processorId",id(),"revision",WorkflowV2Actions.integer(1,Integer.MAX_VALUE)),"processorId"),true),
                tool("processor_list","列出自己的处理器、输入输出契约、修订、启用状态和近期在线执行端数量。",WorkflowV2Actions.object(Map.of()),true),
                tool("processor_save","按修订登记或更新处理器。retrySafe 默认应为false；只声明契约，不上传代码或密钥，不启动执行程序。",WorkflowV2Actions.object(Map.of("processorId",id(),"expectedRevision",WorkflowV2Actions.integer(0,Integer.MAX_VALUE),"name",Map.of("type","string","minLength",1,"maxLength",120),"inputSchema",Map.of("type","object"),"outputSchema",Map.of("type","object"),"retrySafe",Map.of("type","boolean"),"enabled",Map.of("type","boolean")),"processorId","expectedRevision","name","inputSchema","outputSchema","retrySafe","enabled"),false));
    }
    public List<Map<String,Object>> executionTools() {
        return List.of(
                tool("processor_worker_create","签发仅能处理指定处理器修订任务的限时执行端凭据，仅本次返回。一个凭据供一个运行实例使用。",WorkflowV2Actions.object(Map.of("processorId",id(),"expectedRevision",WorkflowV2Actions.integer(1,Integer.MAX_VALUE),"name",Map.of("type","string","minLength",1,"maxLength",120),"expiresInDays",WorkflowV2Actions.integer(1,365)),"processorId","expectedRevision","name","expiresInDays"),false),
                tool("processor_worker_list","查询处理器执行端元数据，不返回密钥。",WorkflowV2Actions.object(Map.of("processorId",id()),"processorId"),true),
                tool("processor_worker_revoke","撤销执行端访问；已领取任务按租约失效处理，不强制重放。",WorkflowV2Actions.object(Map.of("workerId",id()),"workerId"),false),
                tool("processing_claim","以自己的已注册执行端身份领取一个任务。没有任务返回available=false；同一instanceId重试已有租约返回同一任务；执行程序每次启动生成新instanceId。不会唤醒离线Agent。",WorkflowV2Actions.object(Map.of("workerId",id(),"instanceId",id()),"workerId","instanceId"),false),
                tool("processing_renew","续租当前任务，处理耗时超过60秒时需周期调用。",WorkflowV2Actions.object(Map.of("workerId",id(),"taskId",id(),"leaseToken",id()),"workerId","taskId","leaseToken"),false),
                tool("processing_complete","提交任务output或error二者之一。输出必须满足契约，重复提交相同结果不重复续接。",WorkflowV2Actions.object(Map.of("workerId",id(),"taskId",id(),"leaseToken",id(),"output",Map.of("type","object"),"error",Map.of("type","string","minLength",1,"maxLength",500)),"workerId","taskId","leaseToken"),false),
                tool("processing_get_task","查询自己任务的状态、输入、输出和原因，不返回租约凭据。",WorkflowV2Actions.object(Map.of("taskId",id()),"taskId"),true));
    }
    public Object execute(String name,Map<String,Object> args,boolean authoring) {
        var definition=(authoring?authoringTools():executionTools()).stream().filter(t -> t.get("name").equals(name)).findFirst().orElseThrow();
        AgentInputValidator.validate(args,(Map<?,?>)definition.get("inputSchema"),"arguments");
        return switch(name) {
            case "processor_get_contract" -> contract();
            case "processor_get" -> args.containsKey("revision")?store.processor((String)args.get("processorId"),((Number)args.get("revision")).intValue()):store.processor((String)args.get("processorId"));
            case "processor_list" -> store.processors();
            case "processor_save" -> service.save((String)args.get("processorId"),((Number)args.get("expectedRevision")).intValue(),(String)args.get("name"),mapper.valueToTree(args.get("inputSchema")),mapper.valueToTree(args.get("outputSchema")),(Boolean)args.get("retrySafe"),(Boolean)args.get("enabled"));
            case "processor_worker_create" -> service.issue((String)args.get("processorId"),((Number)args.get("expectedRevision")).intValue(),(String)args.get("name"),((Number)args.get("expiresInDays")).intValue());
            case "processor_worker_list" -> store.workers((String)args.get("processorId"));
            case "processor_worker_revoke" -> {store.revokeWorker((String)args.get("workerId"));yield Map.of("revoked",true);}
            case "processing_get_task" -> service.task((String)args.get("taskId"));
            case "processing_claim" -> service.claim(service.managedWorker((String)args.get("workerId")),(String)args.get("instanceId"));
            case "processing_renew" -> service.renew(service.managedWorker((String)args.get("workerId")),(String)args.get("taskId"),(String)args.get("leaseToken"));
            case "processing_complete" -> {
                if(args.containsKey("output")==args.containsKey("error")) throw new IllegalArgumentException("output和error必须且只能提供一个");
                yield service.complete(service.managedWorker((String)args.get("workerId")),(String)args.get("taskId"),(String)args.get("leaseToken"),mapper.valueToTree(args.get("output")),(String)args.get("error"));
            }
            default -> throw new IllegalArgumentException("未知处理任务操作");
        };
    }
    private Object contract() {
        return Map.of("lifecycle",List.of("processor_save登记JSON输入输出契约，显式配置retrySafe","processor_worker_create获得指定处理器修订的受限凭据","本地执行程序主动claim/renew/complete，无需入站端口、公网IP或域名","工作流process步骤映射输入，steps.<id>.<字段>引用必填输出","workflow_get_run查询等待状态；切走应用后workflow_resume显式继续"),
                "step",Map.of("id","answer","type","process","processor","myProcessor","processorRevision",1,"with",Map.of("text",Map.of("ref","steps.stt.text")),"timeoutSeconds",300),
                "http",Map.of("basePath","/api/v1/sdui/processing/worker","claim","POST /claim {credential,instanceId}","renew","POST /renew {credential,taskId,leaseToken}","complete","POST /complete {credential,taskId,leaseToken,output} 或 error"),
                "limits",List.of("输入输出为object，最多64KiB；不传运行内音频对象，STT文字可传","单执行端最多一个有效租约，60秒租约，需续租；无任务建议1秒后再领取","处理等待1至3600秒，不占运行线程或设备执行保留；不自动停止仍在播放的音频","默认租约丢失标unknown，不自动重投；retrySafe=true最多领取3次","持久等待点可跨服务重启；正在执行的设备动作重启后标unknown，不重放","结果到达不代表立即播放，需设备在线、资源空闲、应用前台符合；可查询result_ready","已取消、过期、卸载或解绑的业务不由迟到结果激活；开发Agent并非持续在线执行端"),
                "runner","scripts/workflow_worker.py --help；处理函数和模型API凭据由用户执行环境提供，平台不托管代码");
    }
}
