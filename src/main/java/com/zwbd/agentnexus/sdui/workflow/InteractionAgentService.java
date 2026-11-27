package com.zwbd.agentnexus.sdui.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.agent.AgentInputValidator;
import com.zwbd.agentnexus.sdui.agent.AgentToolTransport;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.util.*;

/** Recommended event-based authoring path; ordinary display/notify remains independent. */
@Service
@RequiredArgsConstructor
public class InteractionAgentService {
    private final WorkflowV2Store definitions;
    private final InteractionStore entries;
    private final InteractionProtocol protocol;
    private final WorkflowInteractionRuntime runtime;
    private final ObjectMapper mapper;

    public List<Map<String,Object>> authoringTools() {
        var candidate=WorkflowV2Actions.object(Map.of("workflowId",workflowId(),"expectedRevision",integer(0,1000000),"definition",Map.of("type","object")),"workflowId","expectedRevision","definition");
        return List.of(
                tool("interaction_get_contract","读取事件互动的完整契约与可直接校验的对讲机样例。真实设备在发起时绑定，接收端无需同一应用入口。",WorkflowV2Actions.object(Map.of("example",Map.of("type","string","enum",List.of("intercom","local","question")))),true),
                tool("interaction_review","校验完整互动定义与预期修订，不保存或操作设备。",candidate,true),
                tool("interaction_save","按修订保存事件互动定义，不操作设备；已有入口使用原冻结定义，重新配置才更新。",candidate,false),
                tool("interaction_list","分页列出已保存的互动定义摘要，每页8项。",WorkflowV2Actions.object(Map.of("offset",integer(0,1000000))),true),
                tool("interaction_get_definition","读取完整互动定义与修订。",WorkflowV2Actions.object(Map.of("workflowId",workflowId()),"workflowId"),true),
                tool("interaction_delete","删除没有设备入口引用的定义；不撤回已发起互动的冻结快照。",WorkflowV2Actions.object(Map.of("workflowId",workflowId()),"workflowId"),false));
    }

    public List<Map<String,Object>> executionTools() {
        return List.of(
                tool("interaction_entry_settings","修改启用、默认入口和排序；expectedSettingsRevision来自入口列表。",WorkflowV2Actions.object(Map.of("workflowId",workflowId(),"deviceId",id(),"expectedSettingsRevision",integer(1,1000000),"enabled",Map.of("type","boolean"),"defaultApp",Map.of("type","boolean"),"order",integer(0,10000)),"workflowId","deviceId","expectedSettingsRevision","enabled","defaultApp","order"),false),
                tool("interaction_update","更新当前互动或本地应用的输入数据，按原inputSchema校验；录放音期间不切屏，后台页面恢复时使用最新数据。",WorkflowV2Actions.object(Map.of("interactionId",id(),"input",Map.of("type","object")),"interactionId","input"),false),
                tool("interaction_configure_entry","将指定修订加入本机应用入口；可设置本应用默认目标，省略时打开后选人。不操作设备。",WorkflowV2Actions.object(Map.of("workflowId",workflowId(),"expectedRevision",integer(1,1000000),"deviceId",id(),"targetDeviceId",id(),"input",Map.of("type","object")),"workflowId","expectedRevision","deviceId"),false),
                tool("interaction_remove_entry","移除本机应用入口；不删除定义或其他设备入口。",WorkflowV2Actions.object(Map.of("workflowId",workflowId(),"deviceId",id()),"workflowId","deviceId"),false),
                tool("interaction_list_entries","查看本机已配置互动入口和默认目标。",WorkflowV2Actions.object(Map.of("deviceId",id()),"deviceId"),true),
                tool("interaction_get_entry","读取一个本机入口的冻结定义、默认输入、默认目标和设置修订。",WorkflowV2Actions.object(Map.of("deviceId",id(),"workflowId",workflowId()),"deviceId","workflowId"),true),
                tool("interaction_show_apps","在终端显示互动应用列表，每页3项，前后翻页；忙时拒绝。",WorkflowV2Actions.object(Map.of("deviceId",id(),"page",integer(0,1000)),"deviceId"),false),
                tool("interaction_open","打开本机互动入口，使用该入口默认目标或显示选人菜单。requestId 找回同一次打开。",WorkflowV2Actions.object(Map.of("deviceId",id(),"workflowId",workflowId(),"requestId",id()),"deviceId","workflowId","requestId"),false),
                tool("interaction_start","一次性发起互动：保存定义的workflowId/expectedRevision与临时definition二选一；省略targetDeviceId时终端选人。接收页面、规则和回复由平台处理。",WorkflowV2Actions.object(Map.of("deviceId",id(),"targetDeviceId",id(),"requestId",id(),"workflowId",workflowId(),"expectedRevision",integer(1,1000000),"definition",Map.of("type","object"),"input",Map.of("type","object")),"deviceId","requestId"),false),
                tool("interaction_get","查询本次互动和逐端实际进展。submitted不等于已播放；unknown不得盲目重发。",WorkflowV2Actions.object(Map.of("interactionId",id()),"interactionId"),true),
                tool("interaction_end","结束本次互动的后续行为，异步清理两端临时页面与音频；响应不代表物理停止已确认。",WorkflowV2Actions.object(Map.of("interactionId",id()),"interactionId"),false));
    }

    public Object execute(String name,Map<String,Object> args,boolean authoring) {
        var tool=(authoring?authoringTools():executionTools()).stream().filter(t -> name.equals(t.get("name"))).findFirst().orElseThrow();
        AgentInputValidator.validate(args,(Map<?,?>)tool.get("inputSchema"),"arguments");
        String id=(String)args.get("workflowId"), device=(String)args.get("deviceId");
        return switch(name) {
            case "interaction_get_contract" -> contract((String)args.getOrDefault("example","intercom"));
            case "interaction_review", "interaction_save" -> {
                JsonNode definition=mapper.valueToTree(args.get("definition"));
                var result=new LinkedHashMap<>(protocol.review(definition));
                int expected=((Number)args.get("expectedRevision")).intValue();
                WorkflowV2Store.Definition current=null;
                try { current=definitions.require(id); }
                catch(OperationFailure e) { if(!"not_found".equals(e.code) || expected!=0) throw e; }
                if(current!=null && !current.definition().has("handlers")) throw new IllegalArgumentException("该ID属于其他工作流，请使用新的互动定义ID");
                int revision=current==null?0:current.revision();
                result.put("revision",revision); result.put("revisionMatches",revision==expected);
                Map<String,Object> before=current==null?Map.of():mapper.convertValue(current.definition(),new com.fasterxml.jackson.core.type.TypeReference<>(){});
                Map<String,Object> after=mapper.convertValue(definition,new com.fasterxml.jackson.core.type.TypeReference<>(){});
                result.put("changes",com.zwbd.agentnexus.sdui.agent.BusinessAuthoringService.compare(before,after));
                if(name.equals("interaction_review")) yield result;
                if(revision!=expected) throw new OperationFailure("revision_conflict",409,"定义修订已变化",result);
                if(!Boolean.TRUE.equals(result.get("ok"))) throw new OperationFailure("invalid_definition",422,"互动定义校验失败",result);
                var saved=definitions.save(id,expected,definition);
                yield Map.of("ok",true,"workflowId",id,"revision",saved.revision(),"definition",saved.definition());
            }
            case "interaction_list" -> entries.definitions(((Number)args.getOrDefault("offset",0)).intValue());
            case "interaction_delete" -> {
                var definition=definitions.require(id); protocol.validate(definition.definition());
                entries.deleteDefinition(id); yield Map.of("ok",true,"deleted",true);
            }
            case "interaction_get_definition" -> { var d=definitions.require(id); protocol.validate(d.definition()); yield Map.of("workflowId",id,"revision",d.revision(),"definition",d.definition()); }
            case "interaction_entry_settings" -> runtime.settings(device,id,((Number)args.get("expectedSettingsRevision")).intValue(),(Boolean)args.get("enabled"),(Boolean)args.get("defaultApp"),((Number)args.get("order")).intValue());
            case "interaction_update" -> runtime.update((String)args.get("interactionId"),input(args));
            case "interaction_configure_entry" -> runtime.configure(id,((Number)args.get("expectedRevision")).intValue(),device,(String)args.get("targetDeviceId"),input(args));
            case "interaction_list_entries" -> runtime.entries(device);
            case "interaction_get_entry" -> runtime.entry(device,id);
            case "interaction_remove_entry" -> { runtime.removeEntry(device,id); yield Map.of("ok",true,"removed",true); }
            case "interaction_show_apps" -> runtime.showEntries(device,((Number)args.getOrDefault("page",0)).intValue());
            case "interaction_open" -> runtime.open(device,id,(String)args.get("requestId"));
            case "interaction_start" -> {
                if(args.containsKey("definition")==args.containsKey("workflowId")) throw new IllegalArgumentException("definition与workflowId必须二选一");
                JsonNode definition;
                if(args.containsKey("workflowId")) {
                    if(!args.containsKey("expectedRevision")) throw new IllegalArgumentException("保存的定义需要expectedRevision");
                    yield runtime.startSaved((String)args.get("requestId"),device,(String)args.get("targetDeviceId"),id,((Number)args.get("expectedRevision")).intValue(),input(args));
                } else {
                    if(args.containsKey("expectedRevision")) throw new IllegalArgumentException("临时definition不接受expectedRevision");
                    definition=mapper.valueToTree(args.get("definition"));
                }
                yield runtime.startWithInput((String)args.get("requestId"),device,(String)args.get("targetDeviceId"),definition,input(args));
            }
            case "interaction_get" -> runtime.status((String)args.get("interactionId"));
            case "interaction_end" -> runtime.end((String)args.get("interactionId"));
            default -> throw new IllegalArgumentException("未知互动操作");
        };
    }

    @SuppressWarnings("unchecked")
    private Map<String,Object> input(Map<String,Object> args) { return (Map<String,Object>)args.getOrDefault("input",Map.of()); }

    private Map<String,Object> contract(String selectedExample) {
        try {
            JsonNode example;
            try(var stream=new ClassPathResource("workflow/interaction-"+selectedExample+"-example.json").getInputStream()) { example=mapper.readTree(stream); }
            JsonNode schema;
            try(var stream=new ClassPathResource("workflow/interaction-definition.schema.json").getInputStream()) { schema=mapper.readTree(stream); }
            return Map.of("example",example,"definitionSchema",schema,
                    "events",List.of("open","receive","capture.completed","audio.completed","<view>.confirm","<view>.select","<view>.timeout"),
                    "actions",List.of("display.view(view)","audio.capture_toggle","audio.play(audio)","interaction.send(audio?,payload?)","view.return","display.text(with)","display.section(with)","light.set(with)","light.off"),
                    "references",List.of("input.<field>","event.audio","event.payload.<field>","event.value"),
                    "rules",List.of("序列最多16步、展开最多64步、嵌套最多4层；if沿用operator/left/right和then/else，无脚本或循环","本机/对端由平台按当前事件方向绑定，回复无需选目标","公共提示、录音页和返回由平台处理；语音播放完成后才执行后续动作","单机roles=[local]不选对端；持久本地页面保留到退出。双机roles=[local,target]发起时选人；120秒互动、3秒提示、10秒回复、最长30秒录音","每设备一个待进入项，较旧项标记未展示；断线或重启不重放","首版仅支持当前用户有权访问的在线设备，不会主动唤醒Agent"));
        } catch(java.io.IOException e) { throw new IllegalStateException(e); }
    }
    private static Map<String,Object> workflowId() { return Map.of("type","string","minLength",1,"maxLength",64,"pattern","^[A-Za-z][A-Za-z0-9_]{0,63}$"); }
    private static Map<String,Object> id() { return Map.of("type","string","minLength",1,"maxLength",128); }
    private static Map<String,Object> integer(int min,int max) { return Map.of("type","integer","minimum",min,"maximum",max); }
    private static Map<String,Object> tool(String name,String description,Map<String,Object> schema,boolean read) {
        return Map.of("name",name,"description",description,"inputSchema",schema,"outputSchema",AgentToolTransport.outputSchema(),"annotations",Map.of("readOnlyHint",read,"destructiveHint",!read,"openWorldHint",false));
    }
}
