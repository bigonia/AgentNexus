package com.zwbd.agentnexus.sdui.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.agent.AgentInputValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.*;

/** Small event form of V2: the same sequential action catalogue, without a second expression language. */
@Service
@RequiredArgsConstructor
public class InteractionProtocol {
    private final ObjectMapper mapper;
    private final WorkflowV2Actions actions;
    private WorkflowV2Protocol valueProtocol;

    @org.springframework.beans.factory.annotation.Autowired
    public void setValueProtocol(WorkflowV2Protocol protocol) { this.valueProtocol = protocol; }

    public boolean needsTarget(JsonNode definition) { return definition.path("roles").size() == 2; }

    public void input(JsonNode definition, JsonNode input) {
        require(input.isObject() && input.toString().length()<=32768,"输入必须为32KB以内的对象");
        valueProtocol.input(input, definition.has("inputSchema") ? definition.get("inputSchema")
                : mapper.valueToTree(WorkflowV2Actions.object(Map.of())));
    }
    private static final Set<String> SPECIAL = Set.of("display.view", "audio.capture_toggle", "audio.play", "interaction.send", "view.return");
    private static final Set<String> DEVICE_ACTIONS = Set.of("display.text", "display.section", "light.set", "light.off", "light.sequence", "display.canvas", "light.sequence.stop");

    public Map<String, Object> review(JsonNode definition) {
        try {
            validate(definition);
            return Map.of("ok", true, "problems", List.of(), "deviceCompatibilityChecked", false);
        } catch (IllegalArgumentException e) {
            String reason=Objects.toString(e.getMessage(),"定义无效");
            String path=reason.startsWith("/")?reason.split(":",2)[0]:"/";
            return Map.of("ok", false, "problems", List.of(Map.of("code","invalid_definition","path",path,"reason",reason)), "deviceCompatibilityChecked", false);
        }
    }

    public void validate(JsonNode d) {
        require(d.toString().length() <= 32_768, "互动定义过大");
        fields(d, Set.of("name", "description", "roles", "views", "operations", "handlers", "inputSchema", "home"), "/");
        text(d.path("name"), 120, "/name");
        if (d.has("description")) text(d.path("description"), 2000, "/description");
        require(d.path("roles").equals(mapper.valueToTree(List.of("local", "target")))
                || d.path("roles").equals(mapper.valueToTree(List.of("local"))), "/roles 必须为 [local] 或 [local,target]");
        if(d.has("inputSchema")) valueProtocol.processingSchema(d.get("inputSchema"));
        require(d.path("views").isObject() && d.path("views").size() <= 8, "/views 必须为最多8页的对象");
        if(d.has("home")) require(!needsTarget(d) && d.path("home").isTextual() && d.path("views").has(d.path("home").asText()),"home必须引用单机应用中的一个页面");
        if(d.has("home")) require(!eventReference(d.path("views").path(d.path("home").asText())),"home页面只能引用input，不能依赖尚未发生的event");
        d.path("views").fields().forEachRemaining(e -> {
            String path="/views/"+e.getKey();
            identifier(e.getKey());
            var view=e.getValue();
            fields(view, Set.of("title", "text", "choices", "sectionType", "fields"), path);
            if(view.has("sectionType")) {
                text(view.get("sectionType"), 100, path+"/sectionType");
                require(view.path("fields").isObject(),path+"/fields 必须为对象");
                require(!view.has("choices") && !view.has("title") && !view.has("text"),path+" 模板页面不能混用简单菜单字段");
                require(!"menu_section".equals(view.get("sectionType").asText()),path+" 菜单请使用 choices");
            } else {
                content(view.path("title"),80,path+"/title");
                content(view.path("text"),500,path+"/text");
                require(!view.has("fields"),path+" 需要sectionType才能设置fields");
                if(view.has("choices")) {
                    require(view.get("choices").isArray() && view.get("choices").size()>=1 && view.get("choices").size()<=3,path+"/choices 需要1至3项");
                    var values=new HashSet<String>();
                    for(var choice:view.get("choices")) {
                        fields(choice,Set.of("label","value"),path+"/choices");
                        text(choice.path("label"),60,path+"/choices/label");
                        text(choice.path("value"),100,path+"/choices/value");
                        require(values.add(choice.get("value").asText()),path+"/choices 的值不能重复");
                    }
                    require(d.path("handlers").has(e.getKey()+".select"),path+" 缺少select处理器");
                }
            }
            references(view,0);
        });
        require(!d.has("operations") || d.path("operations").isObject() && d.path("operations").size() <= 16, "/operations 最多16项");
        require(d.path("handlers").isObject() && d.path("handlers").size() <= 16, "/handlers 最多16项");
        require(d.path("handlers").has("open"), "/handlers 需要 open");
        if(needsTarget(d)) require(d.path("handlers").has("receive"), "/handlers 需要 receive");
        d.path("operations").fieldNames().forEachRemaining(InteractionProtocol::identifier);
        d.path("handlers").fields().forEachRemaining(e -> {
            String name = e.getKey();
            boolean viewEvent=false;
            for(String suffix:List.of(".confirm",".select",".timeout"))
                if(name.endsWith(suffix) && d.path("views").has(name.substring(0,name.length()-suffix.length()))) viewEvent=true;
            require(Set.of("open", "receive", "capture.completed", "audio.completed").contains(name) || viewEvent, "/handlers/" + name + " 不是有效事件");
            try { sequence(d, e.getValue(), new HashSet<>(), 0); }
            catch(IllegalArgumentException error) { throw new IllegalArgumentException("/handlers/"+name+": "+error.getMessage()); }
        });
        d.path("operations").fields().forEachRemaining(e -> sequence(d, e.getValue(), new HashSet<>(Set.of(e.getKey())), 0));
        // Fail before a user records: every recorder needs a completion path.
        if (d.toString().contains("audio.capture_toggle")) require(d.path("handlers").has("capture.completed"), "录音需要 capture.completed 处理器");
    }

    private boolean eventReference(JsonNode node) {
        if(node.isObject() && node.has("ref")) return node.path("ref").asText().startsWith("event");
        for(var child:node) if(eventReference(child)) return true;
        return false;
    }

    private int sequence(JsonNode definition, JsonNode sequence, Set<String> stack, int depth) {
        require(depth <= 4 && sequence.isArray() && sequence.size() <= 16, "动作序列最多16步，调用深度最多4层");
        int expanded = 0;
        for (JsonNode step : sequence) {
            if("if".equals(step.path("type").asText())) {
                fields(step,Set.of("type","condition","then","else"),"条件动作");
                fields(step.path("condition"),Set.of("operator","left","right"),"condition");
                var c=step.path("condition");
                require(Set.of("eq","ne","gt","gte","lt","lte").contains(c.path("operator").asText()) && c.has("left") && c.has("right"),"条件需要operator、left和right");
                references(c,0);
                expanded += sequence(definition,step.path("then"),stack,depth+1);
                expanded += sequence(definition,step.path("else"),stack,depth+1);
                require(expanded<=64,"展开后的动作超过64步");
                continue;
            }
            fields(step, Set.of("action", "operation", "view", "audio", "payload", "with"), "动作");
            require(step.has("action") != step.has("operation"), "动作必须指定 action 或 operation 之一");
            if (step.has("operation")) {
                require(step.size() == 1, "operation 调用不接受其他字段");
                String name = step.path("operation").asText();
                require(definition.path("operations").has(name) && !stack.contains(name), "未知或递归 operation：" + name);
                var next = new HashSet<>(stack); next.add(name);
                expanded += sequence(definition, definition.path("operations").get(name), next, depth + 1);
                require(expanded <= 64, "展开后的动作超过64步");
                continue;
            }
            String action = step.path("action").asText();
            require(SPECIAL.contains(action) || DEVICE_ACTIONS.contains(action), "不支持动作：" + action);
            Set<String> allowed = switch (action) {
                case "display.view" -> Set.of("action", "view");
                case "audio.play" -> Set.of("action", "audio");
                case "interaction.send" -> Set.of("action", "audio", "payload");
                default -> DEVICE_ACTIONS.contains(action) ? Set.of("action", "with") : Set.of("action");
            };
            fields(step, allowed, action);
            if (action.equals("display.view")) require(definition.path("views").has(step.path("view").asText()), "页面不存在");
            if (action.equals("audio.play")) require(step.has("audio"), "audio.play 需要 audio 引用");
            if (step.has("audio")) require(step.path("audio").isObject() && step.path("audio").size()==1
                    && "event.audio".equals(step.path("audio").path("ref").asText()), "audio 必须引用 event.audio");
            if (action.equals("interaction.send")) {
                require(needsTarget(definition),"单机应用不能发送对端互动");
                require(step.has("audio") || step.has("payload"), "发送需要 audio 或 payload");
            }
            if (step.has("payload")) require(step.path("payload").isObject(), "payload 必须为对象或对象引用");
            if (DEVICE_ACTIONS.contains(action)) require(step.path("with").isObject(), action + " 需要 with 对象");
            if (WorkflowV2Actions.creationAction(action)) {
                require(step.path("with").path("creationId").isTextual(), "creationId必须是固定作品版本，不能动态引用");
                var literalArgs = new LinkedHashMap<String, Object>();
                literalArgs.put("creationId", step.path("with").path("creationId").asText());
                for (String key : List.of("repeat", "brightness")) if (step.path("with").has(key) && !step.path("with").get(key).isObject())
                    literalArgs.put(key, mapper.convertValue(step.path("with").get(key), Object.class));
                actions.creationReference(action, literalArgs);
            }
            references(step, 0);
            require(++expanded <= 64, "展开后的动作超过64步");
        }
        return expanded;
    }

    private void references(JsonNode value, int depth) {
        require(depth <= 12, "数据嵌套过深");
        if (value.isObject() && value.has("ref")) {
            require(value.size() == 1 && value.path("ref").isTextual(), "ref 必须为单独的字符串引用");
            String path = value.path("ref").asText();
            require(path.matches("(event|input)(\\.[A-Za-z][A-Za-z0-9_]*)*"), "只支持event和input数据引用");
        } else if (value.isContainerNode()) value.forEach(v -> references(v, depth + 1));
    }

    public Object resolve(JsonNode node, Map<String, Object> event) {
        if (node.isObject() && node.has("ref")) {
            String path=node.path("ref").asText();
            Object current=path.startsWith("input")?event.getOrDefault("$input",Map.of()):event;
            String[] keys=path.split("\\.");
            for (int i=1;i<keys.length;i++) {
                String key=keys[i];
                require(current instanceof Map<?, ?> && ((Map<?, ?>)current).containsKey(key), "事件缺少引用：" + node.path("ref").asText());
                current = ((Map<?, ?>)current).get(key);
            }
            return current;
        }
        if (node.isObject()) {
            var result = new LinkedHashMap<String, Object>();
            node.fields().forEachRemaining(e -> result.put(e.getKey(), resolve(e.getValue(), event)));
            return result;
        }
        if (node.isArray()) { var result = new ArrayList<>(); node.forEach(v -> result.add(resolve(v, event))); return result; }
        return mapper.convertValue(node, Object.class);
    }

    public boolean compare(String operator,Object left,Object right) {
        boolean numeric=left instanceof Number && right instanceof Number;
        int comparison=numeric?new java.math.BigDecimal(left.toString()).compareTo(new java.math.BigDecimal(right.toString())):0;
        boolean equal=numeric?comparison==0:Objects.equals(left,right);
        if(!Set.of("eq","ne").contains(operator) && !numeric) throw new IllegalArgumentException("大小比较只接受数字");
        return switch(operator) {
            case "eq" -> equal; case "ne" -> !equal; case "gt" -> comparison>0;
            case "gte" -> comparison>=0; case "lt" -> comparison<0; case "lte" -> comparison<=0;
            default -> throw new IllegalArgumentException("比较符不支持");
        };
    }

    public void validateDeviceAction(String action, Map<String, Object> args) {
        AgentInputValidator.validate(args, actions.specs().get(action).parameters(), "with");
    }

    private static void fields(JsonNode node, Set<String> allowed, String path) {
        require(node.isObject(), path + " 必须为对象");
        node.fieldNames().forEachRemaining(key -> require(allowed.contains(key), path + " 不支持字段：" + key));
    }
    private static void text(JsonNode node, int max, String path) { require(node.isTextual() && !node.asText().isBlank() && node.asText().length() <= max, path + " 长度必须为1至" + max); }
    private void content(JsonNode node,int max,String path) {
        if(node.isObject()) { require(node.has("ref"),path+" 必须为文本或引用"); references(node,0); }
        else text(node,max,path);
    }
    private static void identifier(String name) { require(name.matches("[A-Za-z][A-Za-z0-9_]{0,63}"), "名称格式无效：" + name); }
    private static void require(boolean condition, String reason) { if (!condition) throw new IllegalArgumentException(reason); }
}
