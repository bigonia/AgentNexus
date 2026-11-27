package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.dto.ExternalTriggerRequest;
import com.zwbd.agentnexus.sdui.dto.ExternalTriggerResponse;
import com.zwbd.agentnexus.sdui.orchestration.trigger.ExternalTriggerService;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerOutcome;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;


/**
 * 外部触发器入站接口 —— **业务使用方**发起的调用从这里进来。
 *
 * <h2>路径形状就是路由键</h2>
 * <pre>
 * POST /api/v1/sdui/businesses/{businessId}/triggers/{triggerName}
 *      { "credential": "xc_…", "idempotencyKey": "…", "values": { … } }
 * </pre>
 * <p>R28/R29 将外部触发身份定义为部署签发的 {@code EXTERNAL} 凭据。这里由
 * {@code triggerName} 在路径上，凭据在 body 里（它不能进 URL——
 * URL 会进访问日志、进浏览器历史、被随意转发）。{@code businessId} 不是路由键的一部分，
 * 它是一次**断言**：与凭据所属的部署对不上就拒绝，避免"调错业务却照样执行"。</p>
 *
 * <h2>为什么这个接口不用 {@code ApiResponse} 包一层</h2>
 * <p>本仓库其余接口服务于内置前端与控制台，统一用"HTTP 200 + 业务 code"是本地的既有约定。
 * 这一条不同：它服务于**外部系统**，调用方是别的团队的程序，它们按 HTTP 状态码做重试与告警
 * （401 该换凭据、404 该去部署、400 该改请求、429/5xx 该退避重试）。
 * 把 4xx 包进 200 会让这些判断全部退化成"解析 message 字符串"，而 message 是给人读的、会改。
 * 因此这里返回**真实的 HTTP 状态码**与平铺的 body。状态码由服务层的拒绝原因决定，
 * 控制层不猜。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/sdui/businesses")
@RequiredArgsConstructor
public class ExternalTriggerController {

    private final ExternalTriggerService triggers;
    private final com.zwbd.agentnexus.sdui.orchestration.contract.InteractionTokenPort tokens;
    private final com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope tenants;
    private final com.zwbd.agentnexus.security.PlatformUserService users;

    /**
     * 发起一次外部触发器调用。
     *
     * @param idempotencyKeyHeader 幂等键的另一种传法。header 优先于 body 里的同名字段——
     *                             幂等键通常由**调用方的基础设施**（网关、重试中间件）生成，
     *                             那些组件只会改 header，不会去改 body
     */
    @PostMapping("/{businessId}/triggers/{triggerName}")
    public ResponseEntity<ExternalTriggerResponse> trigger(
            @PathVariable String businessId,
            @PathVariable String triggerName,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKeyHeader,
            @RequestBody(required = false) ExternalTriggerRequest body) {
        ExternalTriggerRequest payload = body == null ? new ExternalTriggerRequest(null, null, Map.of()) : body;
        String idempotencyKey = idempotencyKeyHeader != null && !idempotencyKeyHeader.isBlank()
                ? idempotencyKeyHeader.trim()
                : normalize(payload.idempotencyKey());

        String credential = normalize(payload.credential());
        var token = tokens.resolveExternal(credential);
        if (token.isEmpty()) {
            return ResponseEntity.status(401).body(new ExternalTriggerResponse.Rejected(
                    false, TriggerOutcome.Codes.UNKNOWN_CREDENTIAL, "外部调用凭据无效或已撤销", java.util.List.of()));
        }
        TriggerOutcome outcome = tenants.callWith(token.get().deviceId(), () -> {
            String owner = com.zwbd.agentnexus.common.web.GlobalContext.getUserId();
            if (com.zwbd.agentnexus.common.web.GlobalContext.DEFAULT_USER_ID.equals(owner)
                    || !users.require(owner).enabled()) {
                return new TriggerOutcome.Rejected(TriggerOutcome.Codes.UNKNOWN_CREDENTIAL, 401,
                        "设备未绑定有效用户", java.util.List.of());
            }
            return triggers.accept(businessId, triggerName, credential, idempotencyKey, payload.values());
        });

        if (outcome instanceof TriggerOutcome.Accepted accepted) {
            TriggerOutcome.Invocation invocation = accepted.invocation();
            ExternalTriggerResponse.Accepted data = new ExternalTriggerResponse.Accepted(
                    true, invocation.duplicate(), invocation.invocationId(), invocation.runId(),
                    invocation.businessId(), invocation.deploymentId(),
                    invocation.deviceId(), invocation.flowKey(), invocation.triggerSource(), invocation.startedAt(),
                    invocation.status(), invocation.terminal(), invocation.stoppedAtIndex(), invocation.stoppedAtAction(),
                    invocation.error(), invocation.stepSummaries());
            return ResponseEntity.ok(data);
        }

        TriggerOutcome.Rejected rejected = (TriggerOutcome.Rejected) outcome;
        ExternalTriggerResponse.Rejected data = new ExternalTriggerResponse.Rejected(
                false, rejected.code(), rejected.message(), rejected.details());
        log.info("外部触发被拒绝: business={}, trigger={}, error={}", businessId, triggerName, rejected.code());
        return ResponseEntity.status(rejected.status()).body(data);
    }

    private static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }
}
