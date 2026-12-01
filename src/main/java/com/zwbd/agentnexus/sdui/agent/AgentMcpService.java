package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.security.AgentTokenService;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneService;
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
        if (access.authoring()) result.addAll(processing.authoringTools());
        if (access.execution()) result.addAll(processing.executionTools());
        result.addAll(creations.tools(access.authoring()));
        return List.copyOf(result);
    }

    public Map<String, Object> execute(String name, Map<String, Object> args) {
        var access = access();
        if (creations.tools(access.authoring()).stream().anyMatch(t -> name.equals(t.get("name"))))
            return transport.normalize(creations.execute(name, args, access.authoring()));
        if(processing.authoringTools().stream().anyMatch(t -> name.equals(t.get("name")))) {
            if(!access.authoring()) throw denied("处理器创作");
            return transport.normalize(processing.execute(name,args,true));
        }
        if(processing.executionTools().stream().anyMatch(t -> name.equals(t.get("name")))) {
            if(!access.execution()) throw denied("处理任务执行");
            return transport.normalize(processing.execute(name,args,false));
        }
        if (name.equals("set_volume") && !access.execution()) throw denied("设备音量控制");
        var result = presentation.execute(name, args);
        if (name.equals("get_product_info")) {
            result = new java.util.LinkedHashMap<>(result);
            result.put("access", Map.of("authoring", access.authoring(), "execution", access.execution()));
            result.put("automation", Map.of("contractOperation", "app_contract", "discoveryTool", "nexus_discover",
                    "instructions", "统一业务使用角色、页面、具名操作和入口；保存后冻结安装，按安装查询运行。普通展示和通知无需定义应用。",
                    "interactionBoundary", "跨设备动作通过明确角色绑定表达；只调用安装冻结的入口，不自动唤醒离线 Agent。"));
        }
        return result;
    }

    private AgentDeploymentService.OperationFailure denied(String permission) {
        return new AgentDeploymentService.OperationFailure("permission_required", 403,
                "当前 Token 未授权" + permission + "，请管理员授权后重新连接 MCP", null);
    }
}
