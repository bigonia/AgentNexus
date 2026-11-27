package com.zwbd.agentnexus.sdui.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentManagementService;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceBindings;
import com.zwbd.agentnexus.sdui.orchestration.trigger.FreezeOutcome;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/** Commits the frozen deployment and request identity together, before any device installation. */
@Service
@RequiredArgsConstructor
public class AgentDeploymentRequestService {
    private final JdbcTemplate jdbc;
    private final DeploymentManagementService deployments;
    private final ObjectMapper mapper;

    public record Request(String requestId, String deploymentId, boolean replayed) { }

    @Transactional(isolation = Isolation.SERIALIZABLE)
    public Request freezeOnce(String requestId, String businessId, int revision, DeviceBindings bindings) {
        String owner = GlobalContext.getUserId();
        String fingerprint = json(List.of(businessId, revision, bindings.local(), bindings.targets()));
        jdbc.queryForObject("select pg_advisory_xact_lock(hashtextextended(?, 0))",
                Object.class, json(List.of(owner, requestId)));
        var prior = jdbc.query("select request_fingerprint,deployment_id from sdui_agent_deployment_request where user_id=? and request_id=?",
                (rs, row) -> List.of(rs.getString(1), rs.getString(2)), owner, requestId).stream().findFirst();
        if (prior.isPresent()) {
            if (!fingerprint.equals(prior.get().get(0))) {
                throw new AgentDeploymentService.OperationFailure("request_conflict", 409,
                        "requestId 已用于不同的业务修订或设备绑定，请保留原请求或使用新的 requestId", null);
            }
            return new Request(requestId, prior.get().get(1), true);
        }
        FreezeOutcome outcome = deployments.freeze(businessId, bindings.local(), bindings.targets(), revision);
        if (outcome instanceof FreezeOutcome.Rejected rejected) {
            throw new AgentDeploymentService.OperationFailure(rejected.code(),
                    FreezeOutcome.Codes.EDIT_CONFLICT.equals(rejected.code()) ? 409 : 422,
                    rejected.message(), rejected);
        }
        String deploymentId = ((FreezeOutcome.Frozen) outcome).deploymentId();
        int inserted = jdbc.update("insert into sdui_agent_deployment_request(user_id,request_id,request_fingerprint,deployment_id) values (?,?,?,?) "
                        + "on conflict (user_id,request_id) do nothing", owner, requestId, fingerprint, deploymentId);
        if (inserted != 1) {
            // Roll back this snapshot as well; a concurrent transaction committed the request first.
            throw new AgentDeploymentService.OperationFailure("concurrent_change", 409,
                    "部署请求已由并发调用提交，请保留原 requestId 查询或重试", null);
        }
        return new Request(requestId, deploymentId, false);
    }

    @Transactional(readOnly = true)
    public Optional<Request> find(String requestId) {
        return jdbc.query("select deployment_id from sdui_agent_deployment_request where user_id=? and request_id=?",
                (rs, row) -> new Request(requestId, rs.getString(1), true), GlobalContext.getUserId(), requestId).stream().findFirst();
    }

    private String json(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalArgumentException("部署请求无法编码", e); }
    }
}
