package com.zwbd.agentnexus.sdui.workflow;

import com.zwbd.agentnexus.sdui.v2.capability.ButtonPresentation;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import com.zwbd.agentnexus.sdui.agent.AgentInputValidator;
import com.zwbd.agentnexus.sdui.agent.AgentToolTransport;
import com.zwbd.agentnexus.sdui.agent.BusinessAuthoringService;
import com.zwbd.agentnexus.sdui.orchestration.ui.UiTemplateCatalog;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** V2 tools reuse the existing authoring/execution grants and transports. */
@Service
@RequiredArgsConstructor
public class WorkflowV2AgentService {
    private final WorkflowV2Store store;
    private final WorkflowV2Protocol protocol;
    private final WorkflowV2Runtime runtime;
    private final WorkflowDeviceInputService inputs;
    private final WorkflowExternalService external;
    private final WorkflowV2Actions actions;
    private final ObjectMapper mapper;
    private final CapabilityQueryService capabilities;
    private final UiTemplateCatalog templates;
    private final com.zwbd.agentnexus.sdui.agent.AgentDeviceService devices;
    private final com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry sceneRegistry;

    public List<Map<String,Object>> authoringTools() {
        var id=identifier();var revision=Map.<String,Object>of("type","integer","minimum",0);
        var candidate=WorkflowV2Actions.object(Map.of("workflowId",id,"expectedRevision",revision,
                "definition",Map.of("type","object","description","完整定义结构通过 workflow_get_contract 按需读取")),"workflowId","expectedRevision","definition");
        return List.of(
            tool("workflow_get_contract","按 section 渐进读取自动化契约。默认 overview；schema 取定义结构，action 必填 action，template 必填 template，example 取单个示例。按 deviceId 获取真实能力，不会默认返回完整手册。",WorkflowV2Actions.object(Map.of("section",Map.of("type","string","enum",List.of("overview","schema","actions","action","templates","template","example","operations","rules")),"template",id,"action",id,"deviceId",id,"example",Map.of("type","string","enum",List.of("external","device_event","menu","capture","processing","creations")))),true),
            tool("workflow_list","列出自己的自动化及启用状态。",WorkflowV2Actions.object(Map.of()),true),
            tool("workflow_get","读取自己的自动化完整 JSON 与当前修订。",WorkflowV2Actions.object(Map.of("workflowId",id),"workflowId"),true),
            tool("workflow_review","校验完整候选并返回差异和定位问题；不保存，不操作设备。新建 expectedRevision=0。",candidate,true),
            tool("workflow_save","按修订保存完整 JSON 定义；保存不要求Lua模块已激活；启用时检查真实可用性，启用或运行中须先停用。",candidate,false),
            tool("workflow_delete","删除未启用且未运行的自动化定义；历史运行记录保留。",WorkflowV2Actions.object(Map.of("workflowId",id),"workflowId"),false));
    }
    public List<Map<String,Object>> executionTools() {
        var id=identifier();var rev=Map.<String,Object>of("type","integer","minimum",1);
        return List.of(
            tool("workflow_apps_show","在终端显示统一应用列表，每页3项并可翻页；录放音期间不切换。",WorkflowV2Actions.object(Map.of("deviceId",id),"deviceId"),false),
            tool("workflow_apps_list","分页查询已安装应用摘要，含状态、入口排序和默认启动项，不含冻结定义与历史事件；workflow_status(workflowId)读取详情。",WorkflowV2Actions.object(Map.of("deviceId",id,"offset",Map.of("type","integer","minimum",0)),"deviceId"),true),
            tool("workflow_app_configure","设置应用列表顺序与默认启动入口；expectedRevision 使用 deployment.revision，排序不影响执行顺序。",WorkflowV2Actions.object(Map.of("workflowId",id,"expectedRevision",rev,"defaultApp",Map.of("type","boolean"),"order",Map.of("type","integer","minimum",0,"maximum",10000)),"workflowId","expectedRevision","defaultApp","order"),false),
            tool("workflow_open","打开已安装且启用的应用入口；资源忙时不抢占，请等待结束或正常停止后再试。",WorkflowV2Actions.object(Map.of("workflowId",id),"workflowId"),false),
            tool("workflow_uninstall","卸载持久应用，保留工作流定义和历史记录；离线也生效。",WorkflowV2Actions.object(Map.of("workflowId",id),"workflowId"),false),
            tool("device_get_inputs","查询设备 A/B/C 按钮名称与原始事件标识、系统保留用途、菜单原生操作、当前应用和输入模拟支持状态。",WorkflowV2Actions.object(Map.of("deviceId",id),"deviceId"),true),
            tool("device_simulate_input","模拟当前应用按钮短按的预留入口。需要终端实现输入注入和关联回执；当前明确返回 terminal_support_required，不直接执行工作流。",WorkflowV2Actions.object(Map.of("deviceId",id,"expectedAppId",id,"expectedSceneId",id,"event",Map.of("type","string","minLength",1,"maxLength",100),"requestId",Map.of("type","string","minLength",1,"maxLength",120)),"deviceId","expectedAppId","event","requestId"),false),
            tool("workflow_get_operations","查询已安装冻结修订的具名操作、输入结构、对外导出和按钮绑定。",WorkflowV2Actions.object(Map.of("workflowId",id),"workflowId"),true),
            tool("workflow_invoke","调用已安装应用明确导出的具名操作，不切换前台；requestId 用于幂等重试。",WorkflowV2Actions.object(Map.of("workflowId",id,"expectedRevision",rev,"operation",id,"requestId",Map.of("type","string","minLength",1,"maxLength",120),"input",Map.of("type","object")),"workflowId","expectedRevision","operation","requestId","input"),false),
            tool("workflow_external_grant","为指定部署修订签发仅能调用指定导出操作的 HTTP 凭据。凭据仅本次返回，禁止把管理 Token 分发给外部系统。",WorkflowV2Actions.object(Map.of("workflowId",id,"expectedRevision",rev,"operations",Map.of("type","array","minItems",1,"maxItems",16,"items",id),"expiresInDays",Map.of("type","integer","minimum",1,"maximum",365)),"workflowId","expectedRevision","operations","expiresInDays"),false),
            tool("workflow_external_list","查询应用外部凭据元数据，不返回密钥。",WorkflowV2Actions.object(Map.of("workflowId",id),"workflowId"),true),
            tool("workflow_external_revoke","撤销一个外部调用凭据，阻止后续外部请求。",WorkflowV2Actions.object(Map.of("workflowId",id,"grantId",id),"workflowId","grantId"),false),
            tool("workflow_run","运行已保存的 external 自动化，产生真实设备动作。相同 requestId 和参数找回同一运行，超时不要换 requestId 重试。",WorkflowV2Actions.object(Map.of("workflowId",id,"expectedRevision",rev,"requestId",Map.of("type","string","minLength",1,"maxLength",128),"input",Map.of("type","object")),"workflowId","expectedRevision","requestId","input"),false),
            tool("workflow_enable","持久安装并启用应用。external 启用为后台调用应用，不安装页面入口；签发 HTTP 凭据前先启用。workflow_run 可直接运行保存的 external 定义。",WorkflowV2Actions.object(Map.of("workflowId",id,"expectedRevision",rev),"workflowId","expectedRevision"),false),
            tool("workflow_disable","阻止设备事件新触发并请求取消后续步骤；终端规则清理按实际回执报告。",WorkflowV2Actions.object(Map.of("workflowId",id),"workflowId"),false),
            tool("workflow_status","查看持久部署、入口激活状态、冻结修订和恢复错误。",WorkflowV2Actions.object(Map.of("workflowId",id),"workflowId"),true),
            tool("workflow_list_events","查询最近50次按键或菜单选择事件受理回执，包括 accepted/rejected/ignored/unknown、原因及 runId。无运行记录时先查本工具。",WorkflowV2Actions.object(Map.of("workflowId",id),"workflowId"),true),
            tool("workflow_get_run","查询自己的一次自动化运行，包含逐步骤确认点与已执行部分。",WorkflowV2Actions.object(Map.of("runId",id),"runId"),true),
            tool("workflow_list_runs","查询某个自动化最近50次运行。",WorkflowV2Actions.object(Map.of("workflowId",id),"workflowId"),true),
            tool("workflow_resume","显式允许已有外部结果的运行在当前应用页面继续；仍检查设备、资源与授权，不重放之前步骤。",WorkflowV2Actions.object(Map.of("runId",id),"runId"),false),
            tool("workflow_cancel","请求取消尚未开始的后续步骤，不承诺已下发动作停止。",WorkflowV2Actions.object(Map.of("runId",id),"runId"),false));
    }
    public Object author(String name,Map<String,Object> args) {return execute(name,args,authoringTools());}
    public Object execution(String name,Map<String,Object> args) {return execute(name,args,executionTools());}
    @SuppressWarnings("unchecked")
    private Map<String, Object> appSummaries(Map<String, Object> args) {
        var all = (List<?>) mapper.convertValue(mapper.valueToTree(runtime.listApps((String) args.get("deviceId"))), List.class);
        int offset = ((Number) args.getOrDefault("offset", 0)).intValue();
        if (offset > all.size()) throw new IllegalArgumentException("offset 超出结果数量");
        int end = Math.min(offset + 8, all.size());
        var summaries = new ArrayList<Map<String, Object>>();
        for (Object item : all.subList(offset, end)) {
            var summary = new LinkedHashMap<>((Map<String, Object>) item);
            summary.remove("recentEvents");
            if (summary.get("deployment") instanceof Map<?, ?> deployment) {
                var compact = new LinkedHashMap<>((Map<String, Object>) deployment);
                if (compact.remove("definition") instanceof Map<?, ?> definition) summary.put("name", definition.get("name"));
                compact.remove("owner"); compact.remove("createdBy");
                summary.put("deployment", compact);
            }
            summary.put("nextAction", "使用 workflow_status(workflowId) 读取冻结定义与完整状态；workflow_list_events 查事件");
            summaries.add(summary);
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("apps", summaries); result.put("total", all.size());
        if (end < all.size()) result.put("nextOffset", end);
        result.put("nextAction", "按 nextOffset 翻页，使用 workflow_status(workflowId) 读取单个应用详情");
        return result;
    }

    private Object execute(String name,Map<String,Object> args,List<Map<String,Object>> tools) {
        var tool=tools.stream().filter(t -> t.get("name").equals(name)).findFirst().orElseThrow(() -> new IllegalArgumentException("该入口未开放此自动化操作"));
        AgentInputValidator.validate(args,(Map<?,?>)tool.get("inputSchema"),"arguments");
        String id=(String)args.get("workflowId");
        return switch(name) {
            case "workflow_get_contract" -> contract((String)args.get("section"),(String)args.get("action"),(String)args.get("deviceId"),(String)args.get("example"),(String)args.get("template"));
            case "workflow_list" -> store.list().stream().filter(d -> !d.definition().has("handlers")).map(d -> Map.of("workflowId",d.id(),"revision",d.revision(),"name",d.definition().path("name").asText(),"status",runtime.status(d.id()))).toList();
            case "workflow_get" -> detail(store.require(id));
            case "workflow_review","workflow_save" -> {
                yield runtime.edit(id, () -> {
                    int expected=((Number)args.get("expectedRevision")).intValue();
                    JsonNode definition=mapper.valueToTree(args.get("definition"));
                    var review=new LinkedHashMap<>(protocol.reviewDraft(definition));
                    WorkflowV2Store.Definition current=null;
                    try {current=store.require(id);} catch(OperationFailure e) {if(expected!=0)throw e;}
                    int revision=current==null?0:current.revision();
                    review.put("revision",revision);review.put("revisionMatches",revision==expected);
                    Map<String,Object> before=current==null?Map.of():mapper.convertValue(current.definition(),new com.fasterxml.jackson.core.type.TypeReference<>(){});
                    Map<String,Object> after=mapper.convertValue(definition,new com.fasterxml.jackson.core.type.TypeReference<>(){});
                    review.put("changes",BusinessAuthoringService.compare(before,after));
                    if(name.equals("workflow_review"))return review;
                    if(!Boolean.TRUE.equals(review.get("ok")))throw new OperationFailure("invalid_definition",422,"自动化定义未通过校验",review);
                    return detail(store.save(id,revision,definition));
                });
            }
            case "workflow_delete" -> {
                synchronized(runtime) {
                    store.require(id);
                    if(runtime.installed(id)) throw new OperationFailure("app_installed",409,"请先 workflow_uninstall，再删除定义",null);
                    if(runtime.enabled(id)||runtime.busy(id))throw new OperationFailure("workflow_in_use",409,"请先停用并等待运行结束",null);
                    store.delete(id);yield Map.of("workflowId",id,"deleted",true);
                }
            }
            case "workflow_apps_show" -> runtime.showApps((String)args.get("deviceId"));
            case "workflow_apps_list" -> appSummaries(args);
            case "workflow_app_configure" -> runtime.configureApp(id,((Number)args.get("expectedRevision")).intValue(),(Boolean)args.get("defaultApp"),((Number)args.get("order")).intValue());
            case "workflow_open" -> runtime.edit(id, () -> runtime.open(id));
            case "workflow_uninstall" -> runtime.uninstall(id);
            case "device_get_inputs" -> inputs.describe((String)args.get("deviceId"));
            case "device_simulate_input" -> inputs.simulate((String)args.get("deviceId"),(String)args.get("expectedAppId"),(String)args.get("expectedSceneId"),(String)args.get("event"),(String)args.get("requestId"));
            case "workflow_get_operations" -> runtime.operationCatalog(id);
            case "workflow_invoke" -> runtime.invoke(id,((Number)args.get("expectedRevision")).intValue(),(String)args.get("operation"),(String)args.get("requestId"),mapper.valueToTree(args.get("input")));
            case "workflow_external_grant" -> external.issue(id,((Number)args.get("expectedRevision")).intValue(),((List<?>)args.get("operations")).stream().map(String::valueOf).toList(),((Number)args.get("expiresInDays")).intValue());
            case "workflow_external_list" -> external.list(id);
            case "workflow_external_revoke" -> external.revoke(id,(String)args.get("grantId"));
            case "workflow_run" -> runtime.run(id,((Number)args.get("expectedRevision")).intValue(),(String)args.get("requestId"),mapper.valueToTree(args.get("input")));
            case "workflow_enable" -> runtime.edit(id, () -> runtime.enable(id,((Number)args.get("expectedRevision")).intValue()));
            case "workflow_disable" -> runtime.disable(id);
            case "workflow_status" -> runtime.status(id);
            case "workflow_list_events" -> store.events(id);
            case "workflow_get_run" -> store.run((String)args.get("runId"));
            case "workflow_list_runs" -> store.runs(id);
            case "workflow_resume" -> runtime.resume((String)args.get("runId"));
            case "workflow_cancel" -> runtime.cancel((String)args.get("runId"));
            default -> throw new IllegalArgumentException("未知自动化操作");
        };
    }
    private Object detail(WorkflowV2Store.Definition d) {return Map.of("workflowId",d.id(),"revision",d.revision(),"definition",d.definition(),"status",runtime.status(d.id()));}
    private Object contract(String section,String action,String device,String example,String templateName) {
        String selected=section!=null?section:action!=null?"action":example!=null?"example":templateName!=null?"template":"overview";
        if(device!=null && !devices.ownsDevice(device))throw new IllegalArgumentException("设备不存在或不属于当前用户");
        if(selected.equals("schema"))return Map.of("definitionSchema",definitionSchema());
        if(selected.equals("example"))return Map.of("buttonPresentation",ButtonPresentation.contract(),"example",example(example),"nextAction","替换示例设备和参数；按需读取 section=schema/action/template 后 workflow_review");
        if(selected.equals("action") || selected.equals("actions")) {
            var catalogue=actions.catalogue();
            if(selected.equals("actions"))return Map.of("actions",catalogue.keySet().stream().sorted().toList(),"nextAction","section=action 并指定 action 获取单个动作参数和确认点");
            if(action==null || !catalogue.containsKey(action))throw new IllegalArgumentException("请指定有效 action；section=actions 查询名称");
            return Map.of("actions",Map.of(action,catalogue.get(action)));
        }
        var result=new LinkedHashMap<String,Object>();

        result.put("lifecycle", Map.of("create", List.of("读取本契约和 list_devices，替换示例设备与事件占位符", "workflow_review(workflowId,expectedRevision=0,definition)", "校验通过后 workflow_save，取得 revision"),
                "external", "workflow_run(workflowId,expectedRevision,requestId,input)，再 workflow_get_run 直到 finished=true；相同请求标识重试找回原运行",
                "device_event", "workflow_enable(workflowId,expectedRevision)，只在指定页面按键；workflow_list_events 查询受理或拒绝及 runId，再 workflow_get_run",
                "edit", "先 workflow_disable 并等待运行结束；workflow_get 取得当前修订，workflow_review/workflow_save 完整候选，按需重新 workflow_enable",
                "results", "unknown 说明物理效果未确认；查询 detail 和播放状态，不能换 requestId 重放。取消只阻止后续动作。"));
        result.put("creations", Map.of("actions", List.of("light.sequence", "display.canvas"),
                "reference", "with.creationId固定引用list_creations返回的不可变作品版本；repeat/brightness可使用运行参数，不重复填写帧数据。",
                "preflight", "workflow_review检查归属、类型和已知设备限制并返回creationDependencies；workflow_enable安装时固定引用，执行前再次校验。",
                "example", "section=example,example=creations；停止序列用light.sequence.stop，全部关灯用light.off；灯光回执不表示播放结束。"));
        result.put("processingTasks",Map.of("contractTool","processor_get_contract","stepType","process","outputs","steps.<步骤ID>.<必填输出字段>","execution","执行端主动领取任务，无需公网服务；等待点持久化，结果回到同一次运行，不重放此前动作"));
        result.put("applicationOperations",Map.of("operations","最多16个具名操作，每个有 inputSchema、actions 和可选 description；输入和步骤结果独立作用域",
                "reuse","主动作可使用 {id,type:invoke,operation,with} 复用操作；操作内禁止 invoke，避免递归",
                "external","exports 列出可外部调用的操作名；workflow_invoke 调用已安装冻结修订，不自动打开页面",
                "buttons","buttonBindings 是当前 device_event 页面附加的 {event,operation,with} 列表，最多8项；不占用系统导航或菜单原生按键",
                "http","workflow_external_grant 签发指定操作和部署修订的限时凭据；HTTP POST /api/v1/sdui/apps/{workflowId}/operations/{operation}/invoke，body={credential,expectedRevision,requestId,input}；按返回 runId 查询 /api/v1/sdui/apps/{workflowId}/runs/{runId}/query，body={credential}",
                "simulation","device_get_inputs 查询；device_simulate_input 当前需要终端配合，明确拒绝且不产生设备效果"));
        result.put("rules",List.of("JSON 是唯一执行定义；一个前台触发页面，可附加按钮绑定和具名操作外部入口，动作顺序执行，if 选择 then/else 后继续外层序列。",
                "每个操作内步骤 ID 唯一，全部定义最多64步、4层条件；无循环、并行、任意脚本。",
                "字符串不执行内插值；需要引用时使用完整引用对象，原样占位符使用 literal。引用形式 {ref:input.message} 或 {ref:steps.capture.audio}；可引用 event.deviceId/event.name。引用字段用字符串路径，不执行表达式。",
                "标识仅字母开头的字母数字下划线。只允许引用必填输入或当前路径已执行动作的声明输出；分支输出不能在分支外引用。",
                "{literal:值} 可传递含 ref/literal 保留字段的普通对象；input 数据不作引用求值。",
                "设备角色绑定自己的设备，无镜像；device_event 指向同角色非菜单页面及可配置 button；menu_select 指向同角色 menu_section，选择结果通过 event.value 引用。",
                "保存不操作设备；external 用 run 调用，device_event/menu_select 用 enable 后在终端操作。默认失败停止，设备动作顺序执行，不抢占、不按优先级排队、不重放、不跨设备回滚；资源忙时等待正常结束或停止后重试。",
                "应用部署持久保存，重连和服务重启恢复默认入口，不重放旧运行。Token 撤销只影响该凭证，已安装应用归属用户；解绑设备删除部署。",
                "素材动作内部自动准备设备副本，无需同步工具。音频只确认目录声明的阶段，不自动等待播放结束。",
                "支持预定义页面按键和 menu_select 菜单选择及 display.return_list 返回触发列表；不提供任意 Agent 问答、通用输入订阅或外部 Agent 唤醒。"));
        result.put("menuSelection",Map.of("triggerType","menu_select","items","views.fields.items 为1～5个 {label,value}；label 最多48 UTF-8字节，value 非空且不重复，最长128字符；不接受调用方token",
                "eventValue","{ref:event.value}","playback","audio.replace_material 确认停止本调用方旧播放后准备并播放新素材；audio.stop 停止本调用方播放；菜单保持显示，可继续选择；display.return_list 可在播放中返回原菜单。"));
        if(selected.equals("templates") || selected.equals("template")) {
            var supportedTemplates = new LinkedHashMap<String,Object>();
            (device == null ? templates.all() : templates.forDevice(device)).forEach((name,template) -> supportedTemplates.put(name,
                    "menu_section".equals(name) ? new UiTemplateCatalog.Template(template.type(),template.displayName(),true,
                            template.displayFields().stream().map(this::menuField).toList(),template.constraints()) : template));
            if(selected.equals("template")) {
                if(templateName==null || !supportedTemplates.containsKey(templateName))throw new IllegalArgumentException("请指定目标设备支持的 template；section=templates 查看名称");
                return Map.of("template",supportedTemplates.get(templateName));
            }
            return Map.of("templates",supportedTemplates.keySet().stream().sorted().toList(),"nextAction","section=template 并指定 template 获取字段约束，优先提供 deviceId");
        }
        if(selected.equals("operations"))return Map.of("applicationOperations",result.get("applicationOperations"),"processingTasks",result.get("processingTasks"));
        if(selected.equals("rules"))return Map.of("rules",result.get("rules"),"menuSelection",result.get("menuSelection"));
        var overview=new LinkedHashMap<String,Object>();
        overview.put("lifecycle",result.get("lifecycle"));
        overview.put("buttonPresentation",ButtonPresentation.contract());
        overview.put("sections",List.of("schema","actions","action","templates","template","example","operations","rules"));
        overview.put("nextAction","按需读取 section=schema 与单个 action/template/example，不需要一次加载全部契约；创建前 workflow_review");
        if(device!=null) {
            String navigation=sceneRegistry.settings(device).navigationTrigger();
            overview.put("device",Map.of("deviceId",device,"online",capabilities.online(device),"triggers",capabilities.triggers(device).stream()
                    .filter(t -> t.configurable() && t.id().startsWith("button.") && !t.id().equals(navigation)).toList(),"sectionTypes",capabilities.sectionTypes(device)));
        }
        return overview;
    }
    private Map<String,Object> definitionSchema() {
        try(var stream=getClass().getResourceAsStream("/workflow/workflow-v2.schema.json")) {
            if(stream==null)throw new IllegalStateException("自动化定义契约暂不可用");
            return mapper.readValue(stream,new com.fasterxml.jackson.core.type.TypeReference<>(){});
        }catch(java.io.IOException e){throw new IllegalStateException(e);}
    }
    private UiTemplateCatalog.Field menuField(UiTemplateCatalog.Field field) {
        if (field.name().equals("token")) return new UiTemplateCatalog.Field("value","string","选项值","",1,128,null,
                "业务值，选择后通过 event.value 引用；不接受终端 token",true,true,List.of());
        return new UiTemplateCatalog.Field(field.name(),field.type(),field.label(),field.defaultValue(),field.min(),field.max(),field.options(),
                field.description(),field.required(),field.parameterizable(),field.children()==null?List.of():field.children().stream().map(this::menuField).toList());
    }

    private JsonNode example(String example) {
        String path = "creations".equals(example) ? "/workflow/workflow-v2-creations-example.json" : "processing".equals(example) ? "/workflow/workflow-v2-processing-example.json" : "menu".equals(example) ? "/workflow/workflow-v2-menu-example.json" : "device_event".equals(example) ? "/workflow/workflow-v2-device-event-example.json"
                : "capture".equals(example) ? "/workflow/workflow-v2-capture-example.json" : "/workflow/workflow-v2-example.json";
        try(var stream=getClass().getResourceAsStream(path)) {return mapper.readTree(stream);}
        catch(java.io.IOException e){throw new IllegalStateException(e);}
    }
    private static Map<String,Object> identifier() {return Map.of("type","string","minLength",1,"maxLength",64);}
    private static Map<String,Object> tool(String name,String description,Map<String,Object> input,boolean readOnly) {
        return Map.of("name",name,"description",description,"inputSchema",input,"outputSchema",AgentToolTransport.outputSchema(),
                "annotations",Map.of("readOnlyHint",readOnly,"destructiveHint",!readOnly,"openWorldHint",false));
    }
}
