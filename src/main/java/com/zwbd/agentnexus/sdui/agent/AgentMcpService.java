package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.security.AgentTokenService;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneService;
import com.zwbd.agentnexus.sdui.workflow.WorkflowV2AgentService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** One discovery surface; authorization is checked for discovery and every invocation. */
@Service
@RequiredArgsConstructor
public class AgentMcpService {
    private final AgentPresentationService presentation;
    private final WorkflowV2AgentService workflows;
    private final com.zwbd.agentnexus.sdui.workflow.InteractionAgentService interactions;
    private final com.zwbd.agentnexus.sdui.workflow.WorkflowProcessingAgentService processing;
    private final AgentTokenService tokens;
    private final AgentToolTransport transport;
    private final AgentCreationToolService creations;

    public record Access(boolean authoring, boolean execution) { }

    public Access access() {
        String client = TerminalSceneService.clientId();
        if (client.startsWith("agent:")) {
            var identity = tokens.identityById(client.substring(6), GlobalContext.getUserId())
                    .orElseThrow(() -> new AgentDeploymentService.OperationFailure("credential_revoked", 401, "用户或 Token 已失效", null));
            return new Access(identity.authoring(), identity.deployment());
        }
        var auth = SecurityContextHolder.getContext().getAuthentication();
        boolean admin = auth != null && auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN"));
        return new Access(admin, admin);
    }

    public List<Map<String, Object>> tools() {
        var access = access();
        var result = new ArrayList<>(presentation.tools().stream().filter(t -> access.execution() || !"set_volume".equals(t.get("name"))).toList());
        if (access.authoring()) {result.addAll(workflows.authoringTools());result.addAll(processing.authoringTools());result.addAll(interactions.authoringTools());}
        if (access.execution()) {result.addAll(workflows.executionTools());result.addAll(processing.executionTools());result.addAll(interactions.executionTools());}
        result.addAll(creations.tools(access.authoring()));
        return List.copyOf(result);
    }

    public Map<String, Object> execute(String name, Map<String, Object> args) {
        var access = access();
        if (creations.tools(access.authoring()).stream().anyMatch(t -> name.equals(t.get("name"))))
            return transport.normalize(creations.execute(name, args, access.authoring()));
        if(interactions.authoringTools().stream().anyMatch(t -> name.equals(t.get("name")))) {
            if(!access.authoring()) throw denied("互动创作");
            return transport.normalize(interactions.execute(name,args,true));
        }
        if(interactions.executionTools().stream().anyMatch(t -> name.equals(t.get("name")))) {
            if(!access.execution()) throw denied("互动执行");
            if(name.equals("interaction_start") && args.containsKey("definition") && !access.authoring()) throw denied("临时互动创作");
            return transport.normalize(interactions.execute(name,args,false));
        }
        if(processing.authoringTools().stream().anyMatch(t -> name.equals(t.get("name")))) {
            if(!access.authoring()) throw denied("处理器创作");
            return transport.normalize(processing.execute(name,args,true));
        }
        if(processing.executionTools().stream().anyMatch(t -> name.equals(t.get("name")))) {
            if(!access.execution()) throw denied("处理任务执行");
            return transport.normalize(processing.execute(name,args,false));
        }
        if (workflows.authoringTools().stream().anyMatch(t -> name.equals(t.get("name")))) {
            if (!access.authoring()) throw denied("业务创作");
            return transport.normalize(workflows.author(name, args));
        }
        if (workflows.executionTools().stream().anyMatch(t -> name.equals(t.get("name")))) {
            if (!access.execution()) throw denied("自动化执行");
            return transport.normalize(workflows.execution(name, args));
        }
        if (name.equals("set_volume") && !access.execution()) throw denied("设备音量控制");
        var result = presentation.execute(name, args);
        if (name.equals("get_product_info")) {
            result = new java.util.LinkedHashMap<>(result);
            result.put("access", Map.of("authoring", access.authoring(), "execution", access.execution()));
            result.put("automation", Map.of("contractOperation", "interaction_get_contract", "discoveryTool", "nexus_discover",
                    "instructions", "创作单机应用和跨端互动，保存定义后配置本机入口，或一次性发起。缺少权限请管理员授权。普通展示和通知无需定义应用。",
                    "interactionBoundary", "新跨端互动使用 interaction_get_contract；支持运行期选目标和接收侧即时回复，接收端无需同一应用入口。不会自动唤醒离线 Agent。"));
        }
        return result;
    }

    private AgentDeploymentService.OperationFailure denied(String permission) {
        return new AgentDeploymentService.OperationFailure("permission_required", 403,
                "当前 Token 未授权" + permission + "，请管理员授权后重新连接 MCP", null);
    }
}
