package com.zwbd.agentnexus.sdui.workflow;

import com.zwbd.agentnexus.sdui.v2.display.CustomPageValidator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.agent.AgentDeviceService;
import com.zwbd.agentnexus.sdui.orchestration.catalog.CapabilityPackaging;
import com.zwbd.agentnexus.sdui.orchestration.ui.UiTemplateCatalog;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.capability.V2CapabilityProjection;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;

/** Bounded declarative language: explicit typed references, structured branches, no expression evaluator. */
@Service
@RequiredArgsConstructor
public class WorkflowV2Protocol {
    private final ObjectMapper mapper;
    private final WorkflowProcessingStore processing;
    private final WorkflowV2Actions actions;
    private final AgentDeviceService devices;
    private final CapabilityQueryService capabilities;
    private final UiTemplateCatalog templates;
    private final CustomPageValidator customPages;
    private final com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry sceneRegistry;
    private final com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService materials;
    private static final Set<String> TYPES = Set.of("object","array","string","boolean","integer","number");
    public record Problem(String code, String path, String stepId, String reason) { }

    public Map<String,Object> review(JsonNode definition) {
        return review(definition, true);
    }

    public Map<String,Object> reviewDraft(JsonNode definition) {
        return review(definition, false);
    }

    private Map<String,Object> review(JsonNode definition, boolean requireReady) {
        var problems = new ArrayList<Problem>();
        boolean[] checked = {true, requireReady};
        try { validate(definition,problems,checked); }
        catch (IllegalArgumentException e) { problems.add(new Problem("invalid_definition","/","",e.getMessage())); }
        List<Map<String, Object>> dependencies = List.of();
        if (problems.isEmpty()) dependencies = creationDependencies(definition);
        return Map.of("creationDependencies", dependencies, "ok",problems.isEmpty(),"problems",problems,"deviceCompatibilityChecked",checked[0],
                "resourceReadinessChecked",false,"definition",definition,"summary",summary(definition),
                "validationPhase", requireReady ? "execution" : "draft",
                "nextAction", requireReady ? "按真实设备回执确认执行结果" : "可保存草稿；未声明Lua页面的字段契约延后校验，启用或运行时必须通过真实能力检查");
    }

    public void processingSchema(JsonNode value) {
        schema(value,"/schema",0);
        require("object".equals(value.path("type").asText()),"处理器输入输出必须为object");
    }
    private boolean suspends(JsonNode definition,JsonNode steps) {return suspends(definition,steps,0);}
    private boolean suspends(JsonNode definition,JsonNode steps,int depth) {
        if(depth>8) return true;
        for(var step:steps) {
            if(step.path("type").asText().equals("process")) return true;
            if(step.path("type").asText().equals("if") && (suspends(definition,step.path("then"),depth+1) || suspends(definition,step.path("else"),depth+1))) return true;
            if(step.path("type").asText().equals("invoke") && suspends(definition,definition.path("operations").path(step.path("operation").asText()).path("actions"),depth+1)) return true;
        }
        return false;
    }
    private void discardAudioReferences(Map<String,JsonNode> refs) {refs.entrySet().removeIf(e -> e.getValue().path("type").asText().equals("audio"));}

    private void validate(JsonNode d,List<Problem> problems,boolean[] checked) {
        fields(d,"/",Set.of("name","description","devices","inputSchema","trigger","actions","views","operations","exports","buttonBindings"),"name","devices","trigger","actions");
        text(d.path("name"),"/name",120);
        if(d.has("description")) require(d.get("description").isTextual() && d.get("description").asText().length()<=2000,"/description 必须为最长2000字符的字符串");
        require(d.path("devices").isObject() && d.path("devices").size()<=8,"/devices 必须是最多 8 个角色的对象");
        d.path("devices").fields().forEachRemaining(e -> {
            identifier(e.getKey()); text(e.getValue(),"/devices/"+e.getKey(),128);
            require(devices.ownsDevice(e.getValue().asText()),"/devices/"+e.getKey()+" 设备不存在或不属于当前用户");
            if(capabilities.knownSchemaOf(e.getValue().asText()).isEmpty()) checked[0]=false;
        });
        if(d.has("inputSchema")) {
            schema(d.get("inputSchema"),"/inputSchema",0);
            require("object".equals(d.path("inputSchema").path("type").asText()),"/inputSchema 必须声明 object");
        }
        var refs = new LinkedHashMap<String,JsonNode>();
        addProperties(refs,"input",d.path("inputSchema"));
        var trigger=d.path("trigger");
        fields(trigger,"/trigger",Set.of("type","device","event","view"),"type");
        String type=trigger.path("type").asText();
        require(Set.of("external","device_event","menu_select").contains(type),"/trigger/type 必须为 external、device_event 或 menu_select");
        if(type.equals("external")) require(trigger.size()==1,"external 入口只接受 type");
        else {
            require(!d.has("inputSchema") || d.path("inputSchema").path("required").isEmpty(),"设备事件不能要求调用输入");
            String device=role(d,trigger.path("device"));
            if (type.equals("device_event")) {
                text(trigger.path("event"),"/trigger/event",100);
                var schema=capabilities.knownSchemaOf(device).orElseThrow(() -> new IllegalArgumentException("设备事件需要已留存的终端能力"));
                var spec=schema.trigger(trigger.path("event").asText());
                require(spec!=null && spec.configurable() && !trigger.path("event").asText().equals(sceneRegistry.settings(device).navigationTrigger()) && trigger.path("event").asText().startsWith("button."),"首版仅支持终端声明为可配置的 button 交互");
            } else require(!trigger.has("event"),"menu_select 不接受 event，使用菜单原生确认操作");
            text(trigger.path("view"),"/trigger/view",64);
            var view=d.path("views").path(trigger.path("view").asText());
            require(view.isObject(),"/trigger/view 必须引用已声明页面");
            require(trigger.path("device").asText().equals(view.path("device").asText()),"触发页面和事件必须属于同一角色");
            if (type.equals("menu_select")) {
                require("menu_section".equals(view.path("sectionType").asText()),"menu_select 必须引用 menu_section 页面");
                refs.put("event.value",mapper.valueToTree(WorkflowV2Actions.scalar("string")));
            } else require(!"menu_section".equals(view.path("sectionType").asText()),"菜单页请使用 menu_select，不能占用菜单原生按键");
            refs.put("event.deviceId",mapper.valueToTree(WorkflowV2Actions.scalar("string")));
            refs.put("event.name",mapper.valueToTree(WorkflowV2Actions.scalar("string")));
        }
        if(d.has("views")) {
            require(d.path("views").isObject() && d.path("views").size()<=4,"/views 必须为最多 4 页的对象");
            d.path("views").fields().forEachRemaining(e -> {
                identifier(e.getKey()); var view=e.getValue();
                fields(view,"/views/"+e.getKey(),Set.of("device","sectionType","fields"),"device","sectionType","fields");
                String device=role(d,view.path("device")); validateView(device, view.path("sectionType"),view.path("fields"), checked[1]);
                sectionCompatibility(device,view.path("sectionType").asText(),checked);
            });
        }
        var ids=new HashSet<String>(); int[] count={0};
        if(d.has("operations")) {
            require(d.path("operations").isObject() && d.path("operations").size()<=16,"/operations 必须为最多16个具名操作的对象");
            d.path("operations").fields().forEachRemaining(e -> {
                identifier(e.getKey());var op=e.getValue();String path="/operations/"+e.getKey();
                fields(op,path,Set.of("description","inputSchema","actions"),"inputSchema","actions");
                if(op.has("description")) text(op.path("description"),path+"/description",500);
                schema(op.path("inputSchema"),path+"/inputSchema",0);
                require("object".equals(op.path("inputSchema").path("type").asText()),path+"/inputSchema 必须为object");
                var inputs=new LinkedHashMap<String,JsonNode>();addProperties(inputs,"input",op.path("inputSchema"));
                require(op.path("actions").isArray() && !op.path("actions").isEmpty(),path+"/actions 不可为空");
                steps(d,op.path("actions"),path+"/actions",inputs,new HashSet<>(),0,count,problems,checked);
            });
        }
        if(d.has("exports")) {
            require(d.path("exports").isArray() && d.path("exports").size()<=16,"/exports 必须为最多16项的数组");
            var names=new HashSet<String>();
            for(var name:d.path("exports")) {
                require(name.isTextual() && d.path("operations").has(name.asText()),"/exports 必须引用具名操作");
                require(names.add(name.asText()),"/exports 不允许重复操作");
            }
        }
        if(d.has("buttonBindings")) {
            require(type.equals("device_event"),"buttonBindings 只支持 device_event 当前页面，菜单按键使用原生交互");
            require(d.path("buttonBindings").isArray() && d.path("buttonBindings").size()<=8,"/buttonBindings 最多8项");
            var events=new HashSet<String>();events.add(trigger.path("event").asText());
            String device=role(d,trigger.path("device"));
            var known=capabilities.knownSchemaOf(device).orElseThrow();
            for(var binding:d.path("buttonBindings")) {
                fields(binding,"/buttonBindings",Set.of("event","operation","with"),"event","operation","with");
                String event=binding.path("event").asText();var spec=known.trigger(event);
                require(spec!=null && spec.configurable() && event.startsWith("button.") && !event.equals(sceneRegistry.settings(device).navigationTrigger()),"按钮不可配置或属于系统导航："+event);
                require(events.add(event),"按钮绑定重复："+event);
                var op=d.path("operations").path(binding.path("operation").asText());
                require(op.isObject(),"按钮绑定必须引用具名操作");
                validateValue(binding.path("with"),op.path("inputSchema"),refs,"/buttonBindings/with",0);
            }
        }
        steps(d,d.path("actions"),"/actions",refs,ids,0,count,problems,checked);
        require(count[0]>0,"/actions 至少需要一个动作");
    }

    private void steps(JsonNode d,JsonNode list,String path,Map<String,JsonNode> refs,Set<String> ids,int depth,int[] count,List<Problem> problems,boolean[] checked) {
        require(list.isArray(),path+" 必须为数组"); require(depth<=4,"条件嵌套最多 4 层");
        for(int i=0;i<list.size();i++) {
            JsonNode step=list.get(i); String p=path+"/"+i; String id=step.path("id").asText();
            try {
                identifier(id); require(ids.add(id),"步骤 ID 重复："+id); require(++count[0]<=64,"最多 64 个步骤");
                String type=step.path("type").asText();
                if(type.equals("if")) {
                    fields(step,p,Set.of("id","type","condition","then","else"),"id","type","condition","then","else");
                    var c=step.path("condition"); fields(c,p+"/condition",Set.of("operator","left","right"),"operator","left","right");
                    require(Set.of("eq","ne","gt","gte","lt","lte").contains(c.path("operator").asText()),"条件比较符不支持");
                    String left=valueType(c.get("left"),refs),right=valueType(c.get("right"),refs);
                    require(compatible(left,right) || compatible(right,left),"条件两侧类型不一致");
                    if(!Set.of("eq","ne").contains(c.path("operator").asText())) require(Set.of("integer","number").contains(left),"大小比较只支持数字");
                    steps(d,step.path("then"),p+"/then",new LinkedHashMap<>(refs),ids,depth+1,count,problems,checked);
                    steps(d,step.path("else"),p+"/else",new LinkedHashMap<>(refs),ids,depth+1,count,problems,checked);
                    if(suspends(d,step.path("then")) || suspends(d,step.path("else"))) discardAudioReferences(refs);
                } else if(type.equals("process")) {
                    fields(step,p,Set.of("id","type","processor","processorRevision","with","timeoutSeconds"),"id","type","processor","processorRevision","with","timeoutSeconds");
                    WorkflowProcessingStore.Processor processor;
                    try {processor=processing.processor(step.path("processor").asText(),step.path("processorRevision").asInt());}
                    catch(com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure e) {throw new IllegalArgumentException(e.getMessage());}
                    require(processor.enabled(),"处理器已停用");
                    require(step.path("processorRevision").isIntegralNumber() && processor.revision()==step.path("processorRevision").asInt(),"处理器修订不匹配");
                    require(step.path("timeoutSeconds").isIntegralNumber() && step.path("timeoutSeconds").asInt()>=1 && step.path("timeoutSeconds").asInt()<=3600,"处理等待时间须为1至3600秒");
                    validateValue(step.path("with"),processor.inputSchema(),refs,p+"/with",0);
                    discardAudioReferences(refs);
                    addProperties(refs,"steps."+id,processor.outputSchema());
                } else if(type.equals("invoke")) {
                    fields(step,p,Set.of("id","type","operation","with"),"id","type","operation","with");
                    require(!path.startsWith("/operations/"),"具名操作内不允许再次 invoke，避免递归和隐式循环");
                    var op=d.path("operations").path(step.path("operation").asText());
                    require(op.isObject(),"invoke 必须引用具名操作");
                    validateValue(step.path("with"),op.path("inputSchema"),refs,p+"/with",0);
                    if(suspends(d,op.path("actions"))) discardAudioReferences(refs);
                } else {
                    fields(step,p,Set.of("id","type","device","action","with"),"id","type","action","with");
                    require(type.equals("call"),"步骤 type 必须为 call 或 if");
                    var spec=actions.specs().get(step.path("action").asText()); require(spec!=null,"未知动作，请查询 V2 能力目录");
                    if(spec.device()) {
                        String device=role(d,step.path("device"));
                        var known=capabilities.knownSchemaOf(device);
                        if(known.isEmpty()) checked[0]=false;
                        else require(CapabilityPackaging.supports(V2CapabilityProjection.from(known.get()),spec.capability())
                                || known.get().action(spec.capability())!=null,"设备不支持动作 "+step.path("action").asText());
                    } else require(!step.has("device"),"内容处理动作不接受 device");
                    if (step.path("action").asText().equals("display.return_list"))
                        require(d.path("trigger").path("type").asText().equals("menu_select") && step.path("device").equals(d.path("trigger").path("device")),"返回列表只能用于同设备的 menu_select 工作流");
                    if (Set.of("audio.replace_material","audio.toggle_material").contains(step.path("action").asText())) {
                        var known=capabilities.knownSchemaOf(role(d,step.path("device")));
                        if (known.isPresent()) require(known.get().action("audio.resource.stop")!=null,"切歌要求终端支持 audio.resource.stop");
                    }
                    validateValue(step.path("with"),mapper.valueToTree(spec.parameters()),refs,p+"/with",0);
                    if (WorkflowV2Actions.creationAction(step.path("action").asText())) {
                        String action = step.path("action").asText(), device = role(d, step.path("device"));
                        var creationArgs = creationArguments(step.path("with"));
                        actions.creationReference(action, creationArgs);
                        if (capabilities.knownSchemaOf(device).isPresent()) actions.preflightCreation(device, action, creationArgs);
                        else checked[0] = false;
                    }
                    var resource = step.path("with").path("resourceId");
                    if (resource.isObject() && resource.has("literal")) resource = resource.get("literal");
                    if (resource.isTextual()) {
                        var material = materials.find(resource.asText()).orElseThrow(() -> new IllegalArgumentException(p+"/with/resourceId 素材不存在或不属于当前用户"));
                        String action = step.path("action").asText();
                        if (Set.of("audio.material","audio.replace_material","audio.toggle_material").contains(action)) require("pcm_s16le".equals(material.resource().type()),p+" 素材必须为音频");
                        if (action.equals("image.material")) require(com.zwbd.agentnexus.sdui.resource.catalog.SdrResourceCodec.isImage(material.resource().type()),p+" 素材必须为图片");
                    }
                    if(step.path("action").asText().equals("display.text")) sectionCompatibility(role(d,step.path("device")),"text_section",checked);
                    if(step.path("action").asText().equals("display.section")) {
                        var template=step.path("with").path("sectionType");
                        if(template.isTextual()) {
                            String device = role(d,step.path("device"));
                            validateSection(device, template, null, checked[1]);
                            var pageFields = step.path("with").get("fields");
                            if (customPages.custom(template.asText()) && declaredCustomPage(device, template.asText()) && pageFields != null
                                    && !(pageFields.isObject() && pageFields.has("ref"))) {
                                if (pageFields.isObject() && pageFields.size() == 1 && pageFields.has("literal")) pageFields = pageFields.get("literal");
                                customPages.validate(device, template.asText(), pageFields, refs);
                            }
                            sectionCompatibility(device,template.asText(),checked);
                        } else checked[0]=false;
                    }
                    spec.outputs().forEach((key,t) -> refs.put("steps."+id+"."+key,mapper.valueToTree(Map.of("type",t))));
                }
            } catch(IllegalArgumentException e) { problems.add(new Problem("invalid_step",p,id,e.getMessage())); }
        }
    }

    private Map<String, Object> creationArguments(JsonNode with) {
        JsonNode id = with.path("creationId");
        if (id.isObject() && id.size() == 1 && id.has("literal")) id = id.get("literal");
        require(id.isTextual(), "creationId必须固定引用一个作品版本，不能使用ref动态选择");
        var result = new LinkedHashMap<String, Object>(); result.put("creationId", id.asText());
        for (String key : List.of("repeat", "brightness")) if (with.has(key)) {
            JsonNode value = with.get(key);
            if (value.isObject() && value.has("ref")) continue;
            if (value.isObject() && value.size() == 1 && value.has("literal")) value = value.get("literal");
            result.put(key, mapper.convertValue(value, Object.class));
        }
        return result;
    }

    public List<Map<String, Object>> creationDependencies(JsonNode definition) {
        var dependencies = new LinkedHashMap<String, Map<String, Object>>();
        collectCreations(definition.path("actions"), dependencies);
        definition.path("operations").elements().forEachRemaining(operation -> collectCreations(operation.path("actions"), dependencies));
        return List.copyOf(dependencies.values());
    }

    private void collectCreations(JsonNode steps, Map<String, Map<String, Object>> dependencies) {
        if (!steps.isArray()) return;
        for (var step : steps) {
            String action = step.path("action").asText();
            if (step.path("type").asText().equals("call") && WorkflowV2Actions.creationAction(action)) {
                var reference = actions.creationReference(action, creationArguments(step.path("with")));
                dependencies.put((String) reference.get("creationId"), reference);
            }
            if (step.path("type").asText().equals("if")) {
                collectCreations(step.path("then"), dependencies); collectCreations(step.path("else"), dependencies);
            }
        }
    }

    public void validateValue(JsonNode value,JsonNode schema,Map<String,JsonNode> refs,String path,int depth) {
        require(depth<=20,path+" 数据嵌套过深");
        if(value.isObject() && value.has("ref")) {
            require(value.size()==1 && value.path("ref").isTextual(),path+" ref 只接受引用路径");
            var source=refs.get(value.path("ref").asText()); require(source!=null,path+" 引用不存在或不保证已产生");
            require(compatible(source.path("type").asText(),schema.path("x-workflowType").asText(schema.path("type").asText())),path+" 引用类型与参数不匹配"); return;
        }
        if(value.isObject() && value.has("literal")) {
            require(value.size()==1,path+" literal 只能包含字面值");
            literalTree(value.get("literal"),schema,path,depth); return;
        }
        if (value.isTextual()) rejectInterpolation(value.asText(), path);
        validateLiteral(value,schema,path,depth);
        if(value.isObject()) {
            var props=schema.path("properties");
            value.fields().forEachRemaining(e -> { if(props.has(e.getKey())) validateValue(e.getValue(),props.get(e.getKey()),refs,path+"/"+e.getKey(),depth+1); else checkRefs(e.getValue(),refs,depth+1); });
        } else if(value.isArray() && schema.has("items")) for(var item:value) validateValue(item,schema.get("items"),refs,path+"/*",depth+1);
    }

    private void validateLiteral(JsonNode v,JsonNode s,String path,int depth) {
        require(!s.has("x-workflowType"),path+" 必须引用上游音频产物");
        String t=s.path("type").asText();
        require(switch(t) { case "object" -> v.isObject(); case "array" -> v.isArray(); case "string" -> v.isTextual(); case "integer" -> v.isIntegralNumber(); case "number" -> v.isNumber(); case "boolean" -> v.isBoolean(); case "audio" -> false; default -> false; },path+" 必须为 "+t);
        if(s.has("enum")) { boolean found=false; for(var allowed:s.get("enum")) if(allowed.equals(v)) found=true; require(found,path+" 不在允许值中"); }
        if(v.isNumber()) {
            if(s.has("minimum")) require(v.decimalValue().compareTo(s.get("minimum").decimalValue())>=0,path+" 低于最小值");
            if(s.has("maximum")) require(v.decimalValue().compareTo(s.get("maximum").decimalValue())<=0,path+" 超过最大值");
        }
        if(v.isTextual()) { int size=v.asText().codePointCount(0,v.asText().length()); if(s.has("minLength")) require(size>=s.get("minLength").asInt(),path+" 太短"); if(s.has("maxLength")) require(size<=s.get("maxLength").asInt(),path+" 太长"); }
        if(v.isArray()) { if(s.has("maxItems")) require(v.size()<=s.get("maxItems").asInt(),path+" 元素过多"); if(s.has("minItems")) require(v.size()>=s.get("minItems").asInt(),path+" 元素不足"); }
        if(v.isObject()) {
            for(var key:s.path("required")) require(v.has(key.asText()),path+" 缺少 "+key.asText());
            if(s.path("additionalProperties").isBoolean() && !s.get("additionalProperties").asBoolean()) v.fieldNames().forEachRemaining(k -> require(s.path("properties").has(k),path+" 未知字段 "+k));
        }
    }

    private void checkRefs(JsonNode value,Map<String,JsonNode> refs,int depth) {
        require(depth<=20,"参数嵌套过深");
        if(value.isObject() && value.has("literal")) { require(value.size()==1,"literal 不能包含其他字段"); return; }
        if(value.isObject() && value.has("ref")) { require(value.size()==1 && refs.containsKey(value.path("ref").asText()),"引用不存在或格式错误"); return; }
        if (value.isTextual()) rejectInterpolation(value.asText(), "参数");
        if(value.isContainerNode()) value.forEach(v -> checkRefs(v,refs,depth+1));
    }

    public void input(JsonNode value,JsonNode s) {
        // Runtime input is literal data; reserved reference forms are not evaluated here.
        literalTree(value,s,"/input",0);
    }
    private void literalTree(JsonNode v,JsonNode s,String p,int depth) {
        require(depth<=20,"输入嵌套过深"); validateLiteral(v,s,p,depth);
        if(v.isObject()) v.fields().forEachRemaining(e -> {if(s.path("properties").has(e.getKey())) literalTree(e.getValue(),s.path("properties").get(e.getKey()),p+"/"+e.getKey(),depth+1);});
        else if(v.isArray() && s.has("items")) for(var item:v) literalTree(item,s.get("items"),p+"/*",depth+1);
    }
    private void schema(JsonNode s,String p,int depth) {
        require(depth<=8,"输入 Schema 嵌套最多 8 层");
        fields(s,p,Set.of("type","properties","required","additionalProperties","items","enum","minimum","maximum","minLength","maxLength","minItems","maxItems","description"),"type");
        require(TYPES.contains(s.path("type").asText()),p+" 不支持的类型");
        String type=s.path("type").asText();
        for(String keyword:List.of("properties","required","additionalProperties"))
            if(s.has(keyword)) require(type.equals("object"),p+"/"+keyword+" 只适用于 object");
        for(String keyword:List.of("items","minItems","maxItems"))
            if(s.has(keyword)) require(type.equals("array"),p+"/"+keyword+" 只适用于 array");
        for(String keyword:List.of("minLength","maxLength"))
            if(s.has(keyword)) require(type.equals("string"),p+"/"+keyword+" 只适用于 string");
        for(String keyword:List.of("minimum","maximum"))
            if(s.has(keyword)) require(Set.of("integer","number").contains(type),p+"/"+keyword+" 只适用于数字");
        if(s.has("properties")) { require(s.get("properties").isObject(),p+" properties 必须为对象"); s.get("properties").fields().forEachRemaining(e -> {identifier(e.getKey());schema(e.getValue(),p+"/properties/"+e.getKey(),depth+1);}); }
        if(s.has("required")) {require(s.get("required").isArray(),p+" required 必须为数组");for(var k:s.get("required")) require(k.isTextual() && s.path("properties").has(k.asText()),p+" required 必须引用已声明字段");}
        if(s.has("additionalProperties")) require(s.get("additionalProperties").isBoolean(),p+" additionalProperties 必须为布尔值");
        if(s.path("type").asText().equals("array")) {require(s.has("items"),p+" 数组必须声明 items");schema(s.get("items"),p+"/items",depth+1);}
        if(s.has("enum")) require(s.get("enum").isArray() && !s.get("enum").isEmpty(),p+" enum 必须为非空数组");
        for(String k:List.of("minimum","maximum")) if(s.has(k)) require(s.get(k).isNumber(),p+"/"+k+" 必须为数字");
        for(String k:List.of("minLength","maxLength","minItems","maxItems")) if(s.has(k)) require(s.get(k).isIntegralNumber() && s.get(k).canConvertToInt() && s.get(k).asInt()>=0,p+"/"+k+" 必须为非负整数");
        for(var pair:List.of(List.of("minimum","maximum"),List.of("minLength","maxLength"),List.of("minItems","maxItems")))
            if(s.has(pair.get(0)) && s.has(pair.get(1))) require(s.get(pair.get(0)).decimalValue().compareTo(s.get(pair.get(1)).decimalValue())<=0,p+" 最小值不能大于最大值");
    }
    private void addProperties(Map<String,JsonNode> refs,String prefix,JsonNode s) {
        var required=new HashSet<String>();s.path("required").forEach(k -> required.add(k.asText()));
        s.path("properties").fields().forEachRemaining(e -> {if(required.contains(e.getKey())) {refs.put(prefix+"."+e.getKey(),e.getValue());addProperties(refs,prefix+"."+e.getKey(),e.getValue());}});
    }
    public String role(JsonNode definition,JsonNode role) {
        require(role.isTextual() && definition.path("devices").has(role.asText()),"device 必须引用已声明角色");
        return definition.path("devices").get(role.asText()).asText();
    }
    public void validateView(String device, JsonNode type, JsonNode fields) {
        validateView(device, type, fields, true);
    }
    private void validateView(String device, JsonNode type, JsonNode fields, boolean requireDeclared) {
        if (!"menu_section".equals(type.asText())) { validateSection(device, type, fields, requireDeclared); return; }
        fields(fields,"/views/fields",Set.of("title","items"),"items");
        if (fields.has("title")) require(fields.path("title").isTextual() && fields.path("title").asText().getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=64,"菜单标题最多64 UTF-8字节");
        var items=fields.path("items");
        require(items.isArray() && items.size()>=1 && items.size()<=5,"菜单必须包含1～5项");
        var values=new HashSet<String>();
        for (var item:items) {
            fields(item,"/views/fields/items",Set.of("label","value"),"label","value");
            text(item.path("label"),"菜单 label",48);
            require(item.path("label").asText().getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=48,"菜单 label 最多48 UTF-8字节");
            text(item.path("value"),"菜单 value",128);
            require(values.add(item.path("value").asText()),"同一菜单的 value 不得重复");
        }
    }
    private boolean declaredCustomPage(String device, String type) {
        try { customPages.template(device, type); return true; }
        catch (IllegalArgumentException missing) { return false; }
    }
    public void validateSection(String device, JsonNode type,JsonNode fields) {
        validateSection(device, type, fields, true);
    }
    private void validateSection(String device, JsonNode type,JsonNode fields, boolean requireDeclared) {
        if (type.isTextual() && customPages.custom(type.asText())) {
            require(type.asText().matches("custom\\.[A-Za-z][A-Za-z0-9_]{0,63}"), "自定义页面类型不合法");
            if (!requireDeclared && !declaredCustomPage(device, type.asText())) {
                if (fields != null) require(fields.isObject(), "页面 fields 必须为对象");
                return;
            }
            customPages.template(device, type.asText());
            if (fields != null) customPages.validate(device, type.asText(), fields, null);
            return;
        }
        require(type.isTextual() && templates.isValidType(type.asText()) && !templates.get(type.asText()).orElseThrow().interactive(),"首版页面必须使用已声明的非菜单 Section 模板");
        if(fields!=null) require(fields.isObject(),"页面 fields 必须为对象");
    }
    private void sectionCompatibility(String device,String template,boolean[] checked) {
        if (customPages.custom(template)) {
            if (!checked[1] && !declaredCustomPage(device, template)) { checked[0] = false; return; }
            var page = customPages.template(device, template);
            if (!page.available()) {
                checked[0] = false;
                if (checked[1] && capabilities.online(device)) require(false, "Lua页面模块未激活或不可用：" + template);
            }
            return;
        }
        var known=capabilities.knownSchemaOf(device);
        if(known.isEmpty()) {checked[0]=false;return;}
        var schema=known.get();
        require(schema.surface()!=null && schema.surface().ui()!=null && schema.surface().ui().sectionTypes()!=null
                && schema.surface().ui().sectionTypes().contains(template),"设备未声明页面模板 "+template);
    }
    public Map<String,Object> summary(JsonNode d) {
        return Map.of("name",d.path("name").asText(),"trigger",d.path("trigger"),"devices",d.path("devices"),"actions",d.path("actions"));
    }
    private String valueType(JsonNode v,Map<String,JsonNode> refs) {
        require(!v.isObject() || !v.has("operator"),"不支持把复合条件作为比较操作数；请使用嵌套 if");
        if(v.isObject() && v.has("ref")) {require(v.size()==1 && refs.containsKey(v.path("ref").asText()),"条件引用不存在");return refs.get(v.path("ref").asText()).path("type").asText();}
        if(v.isObject() && v.has("literal")) {require(v.size()==1,"literal 格式错误");v=v.get("literal");}
        return v.isIntegralNumber()?"integer":v.isNumber()?"number":v.isTextual()?"string":v.isBoolean()?"boolean":v.isArray()?"array":"object";
    }
    private static void rejectInterpolation(String text, String path) {
        require(!java.util.regex.Pattern.compile("\\{\\s*(?:ref\\s*:\\s*)?(?:input|steps|event)\\.[^{}]+}").matcher(text).find(),
                path+" 不支持字符串内插值；请使用完整 {ref:路径}，原样文本请用 {literal:值}");
    }
    private static boolean compatible(String a,String b) { return a.equals(b) || a.equals("integer") && b.equals("number"); }
    public static void fields(JsonNode n,String p,Set<String> allowed,String... required) {
        require(n.isObject(),p+" 必须为对象"); n.fieldNames().forEachRemaining(k -> require(allowed.contains(k),p+" 未知字段 "+k));
        for(String key:required) require(n.hasNonNull(key),p+" 缺少 "+key);
    }
    public static void identifier(String id) {require(id!=null && id.matches("[A-Za-z][A-Za-z0-9_]{0,63}"),"标识必须以字母开头，只含字母数字下划线，最长64字符");}
    public static void text(JsonNode n,String p,int max) {require(n.isTextual() && !n.asText().isBlank() && n.asText().length()<=max,p+" 必须为非空字符串，最长 "+max);}
    public static void require(boolean test,String reason) {if(!test) throw new IllegalArgumentException(reason);}
}
