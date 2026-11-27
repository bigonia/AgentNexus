package com.zwbd.agentnexus.sdui.workflow;

import com.zwbd.agentnexus.sdui.v2.capability.ButtonPresentation;
import com.zwbd.agentnexus.sdui.agent.AgentDeviceService;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.display.SectionViewResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** Discovery is live. Input injection remains explicitly unavailable until the terminal contract is implemented. */
@Service
@RequiredArgsConstructor
public class WorkflowDeviceInputService {
    private WorkflowInteractionRuntime interactions;
    @org.springframework.beans.factory.annotation.Autowired
    public void setInteractions(@org.springframework.context.annotation.Lazy WorkflowInteractionRuntime interactions) { this.interactions=interactions; }
    private final AgentDeviceService devices;
    private final CapabilityQueryService capabilities;
    private final TerminalSceneRegistry scenes;
    private final SectionViewResolver views;
    private final WorkflowV2Runtime workflows;

    public Map<String,Object> describe(String device) {
        if(!devices.ownsDevice(device)) throw new OperationFailure("not_found",404,"设备不存在",null);
        var schema=capabilities.knownSchemaOf(device);
        var section=views.current(device).orElse(Map.of());
        boolean menu="menu_section".equals(section.get("sectionType"));
        String navigation=scenes.settings(device).navigationTrigger();
        var buttons=new ArrayList<Map<String,Object>>();
        var current=interactions==null?Map.<String,Object>of():interactions.inputContext(device);
        if(current.isEmpty()) current=workflows.currentInputContext(device);
        final var inputContext=current;
        schema.ifPresent(known -> {
            for(var trigger:known.triggers()) {
                if(!trigger.id().startsWith("button.")) continue;
                var item=new LinkedHashMap<String,Object>();
                boolean reserved=trigger.id().equals(navigation);
                String nativeAction=known.surface()!=null && known.surface().ui()!=null
                        ? known.surface().ui().menuNativeInput().getOrDefault(trigger.id(),"") : "";
                item.put("event",trigger.id());
                item.putAll(ButtonPresentation.describe(trigger.id()));
                item.put("systemReserved",reserved);
                item.put("nativeMenuAction",nativeAction);
                item.put("configurable",trigger.configurable() && !reserved && !(menu && !nativeAction.isEmpty()));
                String use=reserved?"system_navigation":menu && !nativeAction.isEmpty()?nativeAction:"unbound";
                if(Boolean.TRUE.equals(inputContext.get("pageActive")) && !reserved && !(menu && !nativeAction.isEmpty())) {
                    if(inputContext.get("trigger") instanceof com.fasterxml.jackson.databind.JsonNode configured && configured.path("event").asText().equals(trigger.id())) use="workflow_primary";
                    if(inputContext.get("buttonBindings") instanceof com.fasterxml.jackson.databind.JsonNode bindings) for(var binding:bindings)
                        if(binding.path("event").asText().equals(trigger.id())) {use="application_operation";item.put("operation",binding.path("operation").asText());}
                }
                item.put("currentUse",use);
                buttons.add(item);
            }
        });
        return Map.of("deviceId",device,"online",capabilities.online(device),"current",current,
                "buttons",buttons,"buttonPresentation",ButtonPresentation.contract(),"simulation",Map.of("available",false,"state","requires_terminal_support",
                "reason","终端尚未实现输入注入与输入处理回执；平台不会直接运行工作流冒充按键",
                "plannedEvents","仅短按；复位、刷机、长按暂不开放"));
    }

    public Object simulate(String device,String app,String scene,String event,String requestId) {
        var info=describe(device);
        if(!capabilities.online(device)) throw new OperationFailure("device_offline",409,"设备离线，未缓存模拟输入",null);
        var current=workflows.currentInputContext(device);
        if(!app.equals(current.get("workflowId")) || !Boolean.TRUE.equals(current.get("pageActive")))
            throw new OperationFailure("app_not_foreground",409,"预期应用不是当前前台页面",current);
        if(scene!=null && !scene.equals(current.get("sceneId")))
            throw new OperationFailure("scene_changed",409,"当前页面已变化",current);
        if(!event.startsWith("button.") || !event.endsWith(".short_press"))
            throw new OperationFailure("input_not_allowed",422,"仅规划支持按钮短按",null);
        var known=capabilities.knownSchemaOf(device).orElseThrow();
        if(known.trigger(event)==null && (known.surface()==null || known.surface().ui()==null || !known.surface().ui().menuNativeInput().containsKey(event)))
            throw new OperationFailure("unknown_input",422,"终端未声明此按钮",null);
        throw new OperationFailure("terminal_support_required",409,"平台入口已开放，按键模拟等待终端实现；本次未发送输入或执行工作流",
                Map.of("deviceId",device,"requestId",requestId,"event",event,"simulation",info.get("simulation")));
    }
}
