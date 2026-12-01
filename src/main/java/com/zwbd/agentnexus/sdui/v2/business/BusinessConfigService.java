package com.zwbd.agentnexus.sdui.v2.business;

import com.zwbd.agentnexus.sdui.orchestration.contract.InteractionToken;

import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 业务配置编排：准备、校验、全量下发、清理与触发。
 *
 * <p>这是平台侧对 01_INTERACTION_MODEL.md §6 的实现入口。三条语义刻意保持独立：</p>
 *
 * <pre>
 * business.reset    清理业务运行状态，不清理连接 / 能力缓存 / 系统命令期望值
 * business.scenes.replace 原子安装或更新一个部署实例，不影响同设备其他实例
 * business.trigger  按 token 触发绑定，只接收一次最终结果
 * </pre>
 *
 * <p>平台侧持有"该设备当前生效的完整配置"，这是 04_PROTOCOL_MODEL.md §9 要求平台承担的兜底职责
 * （重连后重新完整下发）。内存缓存是**快**路径，持久化的部署记录是**对**路径：缓存未命中时回落到
 * {@link ActiveBusinessSource}，把当时固化的那份配置连同冻结的 token 一起取回来。
 * 少了这个回落，平台重启后就会出现"设备连上了、界面还在、按键全不响应"——配置没丢，
 * 只是平台忘了去哪儿找它（缺口 G17 由此收敛）。</p>
 */
@Slf4j
@Service
public class BusinessConfigService {

    /** 设备当前生效的业务状态。 */
    public record ActiveBusinessState(BusinessConfig config, Instant appliedAt, boolean confirmedByDevice,
                                     String instanceId) {}

    /** 准备阶段结果：已注入 token 与版本号的配置，以及本次新签发的 token。 */
    public record Prepared(BusinessConfig config, List<String> issuedTokens, String deploymentId) {}

    private final CapabilityRegistryV2 capabilities;
    private final BusinessConfigValidator validator;
    private final InteractionTokenService tokenService;
    private final PlatformRequestService requests;
    private final V2ProtocolProperties properties;
    private final ApplicationEventPublisher eventPublisher;
    private final ActiveBusinessSource restoredConfigs;
    private com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry sceneRegistry;

    @org.springframework.beans.factory.annotation.Autowired
    public void setSceneRegistry(com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry sceneRegistry) {
        this.sceneRegistry = sceneRegistry;
    }

    private final Map<String, ActiveBusinessState> activeByDevice = new ConcurrentHashMap<>();
    private final Map<String, Map<String, ActiveBusinessState>> activeInstancesByDevice = new ConcurrentHashMap<>();
    private final Map<String, List<String>> instanceInstallOrderByDevice = new ConcurrentHashMap<>();
    private com.zwbd.agentnexus.sdui.v2.display.LocalPageService localPages;
    @org.springframework.beans.factory.annotation.Autowired
    public void setLocalPages(com.zwbd.agentnexus.sdui.v2.display.LocalPageService pages) { this.localPages = pages; }

    private final AtomicLong versionSequence = new AtomicLong();

    public BusinessConfigService(CapabilityRegistryV2 capabilities,
                                 BusinessConfigValidator validator,
                                 InteractionTokenService tokenService,
                                 PlatformRequestService requests,
                                 V2ProtocolProperties properties,
                                 ApplicationEventPublisher eventPublisher,
                                 ActiveBusinessSource restoredConfigs) {
        this.capabilities = capabilities;
        this.validator = validator;
        this.tokenService = tokenService;
        this.requests = requests;
        this.properties = properties;
        this.eventPublisher = eventPublisher;
        this.restoredConfigs = restoredConfigs;
    }

    // ── 校验与准备 ──────────────────────────────────────────────────────────

    /**
     * 只做校验，不下发。供调试接口与工作流部署前预检使用。
     *
     * <p>这是干跑（dry run）：准备阶段的副作用是签发 token，校验结束后必须全部撤销，
     * 否则预检会在注册表里留下永远不会被使用的 token。</p>
     */
    public BusinessConfigValidator.ValidationResult validate(String deviceId, BusinessConfig draft) {
        Prepared prepared = prepare(deviceId, draft);
        try {
            return validator.validate(capabilities.schemaFor(deviceId).orElse(null), prepared.config());
        } finally {
            tokenService.revokeAll(prepared.issuedTokens());
        }
    }

    /**
     * 准备配置：注入配置版本号、为云端 Trigger 与业务上报 Response 生成 token。
     *
     * <p>01§3 要求 token "本身就是云端 Trigger 的控制参数"；01§4 要求平台"在下发绑定时为该
     * Response 提供一个有长度上限的不透明 token"。两者都在这里生成。</p>
     *
     * <p>按**规则组**逐个处理而不是把绑定表拍平：token 注入是逐条绑定的改写，拍平后再重建会丢掉
     * 分组，而分组正是终端激活规则组的依据。</p>
     */
    public Prepared prepare(String deviceId, BusinessConfig draft) {
        return prepareForDeployment(deviceId, draft, null, null);
    }

    /**
     * 部署专用准备：注入 token 与版本号，并为上报 token 填入 {@code deploymentId} + {@code flowKey}。
     *
     * <p>这是 M8 部署下发的入口，与 {@link #prepare} 的区别只有一点：上报 token（{@code
     * platform.interaction.report}）签发时带上部署 id 与环节 key。M6 的完整闭环——终端跑完本地
     * 序列上报、平台据此恢复"哪次部署的哪个环节"——靠的就是这两个字段（D3）；普通 {@link #prepare}
     * 在不知道部署时留空，而部署路径必然知道，留空反而是把已经确定的事实写丢。</p>
     *
     * <p>{@code flowKey} 取该 binding 所属规则组的 {@code name}（{@code SceneCompiler} 产 scene 时
     * 把环节 key 写进了 scene 的 name，见 {@code ScenePlanCodec.sceneToMap}），因此同一个 scene 里
     * 所有上报 token 都指向同一个环节——这正是"一个 scene = 一个环节"的编译结论。</p>
     *
     * @param deploymentId 冻结的部署 id；{@code null} 时退化为普通 prepare（不上报环节定位）
     */
    public Prepared prepareForDeployment(String deviceId, BusinessConfig draft, String deploymentId, String flowKey) {
        long version = versionSequence.incrementAndGet();
        List<String> issued = new ArrayList<>();
        List<BusinessScene> scenes = new ArrayList<>(draft.scenes().size());

        for (BusinessScene scene : draft.scenes()) {
            // 部署路径下，scene 的 name 就是环节 key（编译期写入），作为该 scene 内上报 token 的 flowKey
            String sceneFlowKey = deploymentId == null ? null
                    : (flowKey != null ? flowKey : scene.name());
            List<TriggerBinding> bindings = new ArrayList<>(scene.bindings().size());
            for (TriggerBinding binding : scene.bindings()) {
                bindings.add(prepareBinding(deviceId, binding, issued, deploymentId, sceneFlowKey));
            }
            scenes.add(scene.withBindings(bindings));
        }

        return new Prepared(draft.withScenes(scenes).withVersion(version), issued, deploymentId);
    }

    private TriggerBinding prepareBinding(String deviceId, TriggerBinding binding,
                                          List<String> issued, String deploymentId, String flowKey) {
        TriggerSource source = binding.source() != null
                ? binding.source()
                : TriggerSource.infer(binding.triggerId());
        String triggerToken = binding.token();
        if (source == TriggerSource.PLATFORM && (triggerToken == null || triggerToken.isBlank())) {
            triggerToken = tokenService.issueTriggerToken(deviceId, binding.triggerId(), deploymentId);
            issued.add(triggerToken);
        }

        List<ResponseStep> steps = new ArrayList<>(binding.responses().size());
        for (ResponseStep step : binding.responses()) {
            if (!V2Names.ACTION_PLATFORM_REPORT.equals(step.action())) {
                steps.add(step);
                continue;
            }
            Map<String, Object> params = new LinkedHashMap<>(step.params());
            Object monitor = params.remove("_monitor");
            boolean route = Boolean.TRUE.equals(params.remove("_route"));
            Object existing = params.get("token");
            if (existing == null || String.valueOf(existing).isBlank()) {
                String reportToken = tokenService.issue(InteractionToken.Domain.REPORT, deviceId,
                        binding.triggerId() + (route ? "#route" : monitor == null ? "" : "#local-" + monitor), deploymentId, flowKey);
                params.put("token", reportToken);
                issued.add(reportToken);
            }
            steps.add(step.withParams(params));
        }

        String reportToken = binding.reportToken();
        if (binding.reportAfter() && (reportToken == null || reportToken.isBlank())) {
            reportToken = tokenService.issue(InteractionToken.Domain.REPORT, deviceId,
                    binding.triggerId(), deploymentId, flowKey);
            issued.add(reportToken);
        }
        return new TriggerBinding(binding.triggerId(), source, triggerToken, steps, binding.reportAfter(), reportToken);
    }

    // ── 下发 ────────────────────────────────────────────────────────────────

    /**
     * 全量原子替换业务配置。
     *
     * <p>顺序：能力准入 → 注入 token 与版本 → 校验 → 下发 → 成功后提交本地状态并撤销旧 token。
     * 任一步失败都不改变本地生效状态，也不部分应用。</p>
     */
    public CompletableFuture<PlatformRequestService.Outcome> apply(String deviceId, BusinessConfig draft) {
        try {
            capabilities.requireBusinessAllowed(deviceId);
        } catch (RuntimeException e) {
            // 先做准入再准备：这里失败时还没有签发任何 token，不需要清理
            log.warn("业务配置下发被拒绝: device={}, reason={}", deviceId, e.getMessage());
            return CompletableFuture.completedFuture(
                    PlatformRequestService.Outcome.failure(ProtocolErrors.RESOURCE_EXHAUSTED));
        }
        return applyPrepared(deviceId, prepare(deviceId, draft));
    }

    /**
     * 下发一份**已经准备好**的配置（token 与版本号已注入）。
     *
     * <p>为什么需要这一步：部署路径必须把"设备当时到底收到什么"冻结进部署记录，而这份记录里的
     * token 正是把终端的本地序列与平台续接对上的那把钥匙（M6.1 的 {@code token → 环节}）。
     * 若部署只持久化草稿、由本类在 {@code apply} 内部另行准备，就会落库一份<b>没有 token</b> 的计划，
     * 与真正发出去的报文不一致 —— 排查时两份对不上，且重连重发时无从取材。
     * 因此把"准备"与"下发"拆开，让调用方在同一份 {@link Prepared} 上先冻结、再下发。</p>
     *
     * <p>准入与校验在这里重做一遍，不假设调用方已经做过：{@code Prepared} 只承载数据，
     * 不承载"已通过校验"这个事实。</p>
     */
    public CompletableFuture<PlatformRequestService.Outcome> applyPrepared(String deviceId, Prepared prepared) {
        return applyPrepared(deviceId, prepared, java.util.Set.of());
    }

    public CompletableFuture<PlatformRequestService.Outcome> applyPrepared(String deviceId, Prepared prepared,
            java.util.Set<String> replacedDeployments) {
        try {
            capabilities.requireBusinessAllowed(deviceId);
        } catch (RuntimeException e) {
            // 此时 token 已签发，必须撤销，否则注册表里会留下永远不会被使用的条目
            tokenService.revokeAll(prepared.issuedTokens());
            log.warn("业务配置下发被拒绝: device={}, reason={}", deviceId, e.getMessage());
            return CompletableFuture.completedFuture(
                    PlatformRequestService.Outcome.failure(ProtocolErrors.RESOURCE_EXHAUSTED));
        }

        BusinessConfigValidator.ValidationResult result =
                validator.validate(capabilities.schemaFor(deviceId).orElse(null), prepared.config());
        if (!result.ok()) {
            tokenService.revokeAll(prepared.issuedTokens());
            log.warn("业务配置校验失败，整体拒绝: device={}, errors={}", deviceId, result.errorSummary());
            return CompletableFuture.completedFuture(
                    PlatformRequestService.Outcome.failure(ProtocolErrors.CONFIG_INVALID));
        }

        BusinessConfig config = prepared.config();
        String instanceId = prepared.deploymentId() == null ? "debug" : prepared.deploymentId();
        if (prepared.deploymentId() != null) activeStateOrRestore(deviceId);
        Map<String, ActiveBusinessState> candidate = new LinkedHashMap<>(
                activeInstancesByDevice.getOrDefault(deviceId, Map.of()));
        replacedDeployments.forEach(candidate::remove);
        candidate.put(instanceId, new ActiveBusinessState(config, Instant.now(), true, instanceId));
        List<String> candidateOrder = new ArrayList<>(instanceInstallOrderByDevice.getOrDefault(deviceId, List.of()));
        int replacementIndex = -1;
        for (int index = 0; index < candidateOrder.size(); index++)
            if (replacedDeployments.contains(candidateOrder.get(index))) replacementIndex = index;
        candidateOrder.removeIf(replacedDeployments::contains);
        if (!candidateOrder.contains(instanceId)) candidateOrder.add(
                replacementIndex < 0 ? candidateOrder.size() : Math.min(replacementIndex, candidateOrder.size()), instanceId);
        return sendProjection(deviceId, candidate, candidateOrder)
                .thenApply(outcome -> {
                    if (outcome.ok()) {
                        replacedDeployments.forEach(id -> deactivateForUninstall(deviceId, id));
                        tokenService.retainOnly(deviceId, terminalTokens(candidate));
                        ActiveBusinessState state = new ActiveBusinessState(config, Instant.now(), true, instanceId);
                        Map<String, ActiveBusinessState> instances = activeInstancesByDevice.computeIfAbsent(
                                deviceId, ignored -> new ConcurrentHashMap<>());
                        instances.put(instanceId, state);
                        List<String> order = instanceInstallOrderByDevice.computeIfAbsent(deviceId,
                                ignored -> new java.util.concurrent.CopyOnWriteArrayList<>());
                        synchronized (order) {
                            order.clear();
                            order.addAll(candidateOrder);
                        }
                        activeByDevice.put(deviceId, instances.get(candidateOrder.get(candidateOrder.size() - 1)));
                        log.info("业务配置已生效: device={}, version={}, scenes={}, bindings={}, issuedTokens={}",
                                deviceId, config.configVersion(), config.scenes().size(),
                                config.bindingCount(), prepared.issuedTokens().size());
                    } else {
                        tokenService.revokeAll(prepared.issuedTokens());
                        log.warn("业务配置下发失败，本地状态未改变: device={}, error={}", deviceId, outcome.error());
                    }
                    return outcome;
                });
    }

    /**
     * 清理业务运行状态。
     *
     * <p>01§6.1 明确该操作**不**清理网络连接、设备身份、配网、电源、系统诊断和缓存资源等
     * 系统基础状态。因此这里只撤销本设备业务 token 并移除业务配置。</p>
     */
    public CompletableFuture<PlatformRequestService.Outcome> reset(String deviceId) {
        return reset(deviceId, false);
    }

    /** Deployment credentials belong to deployments, not to the terminal configuration being reset. */
    public CompletableFuture<PlatformRequestService.Outcome> resetForUninstall(String deviceId) {
        return reset(deviceId, true);
    }

    private CompletableFuture<PlatformRequestService.Outcome> reset(String deviceId, boolean preserveExternalCredentials) {
        eventPublisher.publishEvent(new BusinessResetRequestedEvent(deviceId));
        CompletableFuture<PlatformRequestService.Outcome> pending;
        try {
            pending = requests.send(deviceId, V2Names.BUSINESS_RESET, Map.of(),
                    properties.getBusinessResetTimeoutMs());
        } catch (RuntimeException error) {
            eventPublisher.publishEvent(new BusinessResetFailedEvent(deviceId));
            throw error;
        }
        return pending.whenComplete((outcome, error) -> {
            if (error != null || outcome == null || !outcome.ok()) {
                eventPublisher.publishEvent(new BusinessResetFailedEvent(deviceId));
                if (error == null) {
                    log.warn("业务清理失败，保留本地状态: device={}, error={}",
                            deviceId, outcome == null ? "empty_reset_result" : outcome.error());
                }
                return;
            }
            List<String> revoked = preserveExternalCredentials
                    ? tokenService.retainOnly(deviceId, List.of()) : tokenService.revokeAllOfDevice(deviceId);
            activeByDevice.remove(deviceId);
            activeInstancesByDevice.remove(deviceId);
            instanceInstallOrderByDevice.remove(deviceId);
            eventPublisher.publishEvent(new BusinessClearedEvent(
                    deviceId, BusinessClearedEvent.Reason.RESET_REQUESTED));
            log.info("业务已清理并进入无活动业务状态: device={}, revokedTokens={}",
                    deviceId, revoked.size());
        });
    }

    /** Stop restoring a deployment immediately, even when its terminal is currently offline. */
    public void deactivateForUninstall(String deviceId, String instanceId) {
        Map<String, ActiveBusinessState> instances = activeInstancesByDevice.get(deviceId);
        ActiveBusinessState removed = instances == null ? null : instances.remove(instanceId);
        if (removed != null) tokenService.revokeAll(terminalTokens(Map.of(instanceId, removed)));
        List<String> order = instanceInstallOrderByDevice.get(deviceId);
        if (order != null) order.remove(instanceId);
        ActiveBusinessState current = activeByDevice.get(deviceId);
        if (current != null && current.instanceId().equals(instanceId)) {
            List<String> remainingOrder = order == null ? List.of() : List.copyOf(order);
            ActiveBusinessState next = instances == null ? null : remainingOrder.stream()
                    .map(instances::get).filter(java.util.Objects::nonNull).reduce((left, right) -> right).orElse(null);
            if (next == null) activeByDevice.remove(deviceId);
            else activeByDevice.put(deviceId, next);
        }
        eventPublisher.publishEvent(new BusinessInstanceRemovedEvent(deviceId, instanceId));
        if (instances == null || instances.isEmpty()) {
            activeInstancesByDevice.remove(deviceId);
            instanceInstallOrderByDevice.remove(deviceId);
            eventPublisher.publishEvent(new BusinessClearedEvent(
                    deviceId, BusinessClearedEvent.Reason.UNINSTALL_REQUESTED));
        }
    }

    public CompletableFuture<PlatformRequestService.Outcome> uninstallInstance(String deviceId, String instanceId) {
        activeStateOrRestore(deviceId);
        Map<String, ActiveBusinessState> remaining = new LinkedHashMap<>(
                activeInstancesByDevice.getOrDefault(deviceId, Map.of()));
        remaining.remove(instanceId);
        List<String> order = new ArrayList<>(instanceInstallOrderByDevice.getOrDefault(deviceId, List.of()));
        order.remove(instanceId);
        return sendProjection(deviceId, remaining, order).thenApply(outcome -> {
            if (outcome.ok()) deactivateForUninstall(deviceId, instanceId);
            return outcome;
        });
    }

    public CompletableFuture<PlatformRequestService.Outcome> setInstanceOrder(
            String deviceId, String primaryInstanceId, List<String> instanceOrder) {
        activeStateOrRestore(deviceId);
        Map<String, ActiveBusinessState> states = activeInstancesByDevice.getOrDefault(deviceId, Map.of());
        if (instanceOrder == null || instanceOrder.stream().anyMatch(id -> id == null || id.isBlank())
                || !states.keySet().equals(new java.util.LinkedHashSet<>(instanceOrder))
                || new java.util.LinkedHashSet<>(instanceOrder).size() != instanceOrder.size()
                || (!instanceOrder.isEmpty() && !instanceOrder.get(0).equals(primaryInstanceId))
                || (instanceOrder.isEmpty() && primaryInstanceId != null)) {
            return CompletableFuture.completedFuture(
                    PlatformRequestService.Outcome.failure(ProtocolErrors.CONFIG_INVALID));
        }
        List<String> installOrder = new ArrayList<>(instanceOrder);
        java.util.Collections.reverse(installOrder);
        return sendProjection(deviceId, states, installOrder).thenApply(outcome -> {
            if (outcome.ok()) {
                instanceInstallOrderByDevice.put(deviceId, new java.util.concurrent.CopyOnWriteArrayList<>(installOrder));
                if (primaryInstanceId == null) activeByDevice.remove(deviceId);
                else activeByDevice.put(deviceId, states.get(primaryInstanceId));
            }
            return outcome;
        });
    }

    private static List<String> terminalTokens(Map<String, ActiveBusinessState> states) {
        List<String> tokens = new ArrayList<>();
        states.values().forEach(state -> state.config().triggers().forEach(binding -> {
            if (binding.token() != null) tokens.add(binding.token());
            if (binding.reportToken() != null) tokens.add(binding.reportToken());
            binding.responses().forEach(response -> {
                if (V2Names.ACTION_PLATFORM_REPORT.equals(response.action())
                        && response.params().get("token") instanceof String token) tokens.add(token);
            });
        }));
        return tokens;
    }

    private CompletableFuture<PlatformRequestService.Outcome> sendProjection(String deviceId,
            Map<String, ActiveBusinessState> states, List<String> installOrder) {
        var schema = capabilities.schemaFor(deviceId).orElse(null);
        if (schema == null || schema.action(V2Names.BUSINESS_SCENES_REPLACE) == null
                || !schema.action(V2Names.BUSINESS_SCENES_REPLACE).usableInRequest()) {
            return CompletableFuture.completedFuture(
                    PlatformRequestService.Outcome.failure("unsupported_business_scenes_replace"));
        }
        BusinessConfig projection;
        try {
            projection = DeviceBusinessProjection.compose(deviceId, states, installOrder);
            if (sceneRegistry != null) projection = sceneRegistry.project(deviceId, projection, states);
        } catch (IllegalArgumentException e) {
            return CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("projection_invalid: " + e.getMessage()));
        }
        var validation = validator.validate(schema, projection);
        if (!validation.ok()) return CompletableFuture.completedFuture(
                PlatformRequestService.Outcome.failure("projection_invalid: " + validation.errorSummary()));
        Map<String, Object> body = projection.toWireBody();
        log.info("页面目录安装准备: device={}, pages={}, parentLinks={}, initialPage={}", deviceId,
                projection.pages().size(), projection.pages().stream().filter(page -> page.backPageId() != null).count(),
                projection.initialPageId());
        if (localPages != null) localPages.staging(deviceId, projection, (String) body.get("revision"));
        return requests.send(deviceId, V2Names.BUSINESS_SCENES_REPLACE, body).whenComplete((outcome, error) -> {
            if (localPages != null) localPages.applied(deviceId, error == null && outcome != null && outcome.ok());
        }).thenApply(outcome -> {
            if (outcome.ok() && sceneRegistry != null) sceneRegistry.commitOwners(deviceId, states);
            if (outcome.ok() && sceneRegistry != null && sceneRegistry.enabled(deviceId)) {
                var foreground = sceneRegistry.foreground(deviceId);
                if (foreground != null) foreground.confirmed = false;
                eventPublisher.publishEvent(new com.zwbd.agentnexus.sdui.scene.TerminalProjectionAppliedEvent(deviceId));
            }
            return outcome;
        });
    }

    public CompletableFuture<PlatformRequestService.Outcome> recoverProjection(String deviceId) {
        activeStateOrRestore(deviceId);
        Map<String, ActiveBusinessState> states = new LinkedHashMap<>(activeInstancesByDevice.getOrDefault(deviceId, Map.of()));
        List<String> order = List.copyOf(instanceInstallOrderByDevice.getOrDefault(deviceId, List.of()));
        return sendProjection(deviceId, states, order).thenApply(outcome -> {
            Map<String, ActiveBusinessState> current = activeInstancesByDevice.get(deviceId);
            if (current != null) current.replaceAll((id, state) -> new ActiveBusinessState(state.config(), state.appliedAt(), outcome.ok(), id));
            ActiveBusinessState primary = activeByDevice.get(deviceId);
            if (primary != null && current != null) activeByDevice.put(deviceId, current.get(primary.instanceId()));
            states.keySet().forEach(id -> eventPublisher.publishEvent(new BusinessInstanceSyncEvent(deviceId, id, outcome.ok(), outcome.error())));
            return outcome;
        });
    }

    public CompletableFuture<PlatformRequestService.Outcome> refreshProjection(String deviceId) {
        activeStateOrRestore(deviceId);
        return sendProjection(deviceId, new LinkedHashMap<>(activeInstancesByDevice.getOrDefault(deviceId, Map.of())),
                List.copyOf(instanceInstallOrderByDevice.getOrDefault(deviceId, List.of())));
    }

    public Optional<ActiveBusinessState> stateForScene(String deviceId, String sceneId) {
        activeStateOrRestore(deviceId);
        return activeInstancesByDevice.getOrDefault(deviceId, Map.of()).values().stream()
                .filter(state -> state.config().hasScene(sceneId)).findFirst();
    }

    public Optional<ActiveBusinessState> deploymentState(String deviceId, String deploymentId) {
        activeStateOrRestore(deviceId);
        return Optional.ofNullable(activeInstancesByDevice.getOrDefault(deviceId, Map.of()).get(deploymentId));
    }

    /**
     * 显式全设备切换：{@code business.reset → business.scenes.replace}。
     *
     * <p>01§6.3：由平台控制，首期不提供把二者封装为事务的组合命令。若 reset 成功后在替换配置前
     * 断线或更新失败，"终端保持无活动业务状态，不恢复已经清理的旧业务"，平台重连后重新下发完整
     * 配置即可恢复。因此这里的失败处理是"不补偿"，只如实返回错误。</p>
     */
    public CompletableFuture<PlatformRequestService.Outcome> switchBusiness(String deviceId, BusinessConfig draft) {
        return reset(deviceId).thenCompose(resetOutcome -> {
            if (!resetOutcome.ok()) {
                return CompletableFuture.completedFuture(resetOutcome);
            }
            return apply(deviceId, draft);
        });
    }

    /**
     * 按 token 触发终端预设的响应序列。
     *
     * <p>01§3：找不到 token、当前无活动业务或执行资源不足时返回错误；平台请求"只接收整条响应序列的
     * 一次最终成功或错误结果"。</p>
     */
    public CompletableFuture<PlatformRequestService.Outcome> trigger(String deviceId, String token) {
        InteractionToken binding = tokenService.resolveTrigger(token).orElse(null);
        if (binding == null || !deviceId.equals(binding.deviceId())) {
            return CompletableFuture.completedFuture(
                    PlatformRequestService.Outcome.failure(ProtocolErrors.BINDING_NOT_FOUND));
        }
        if (!confirmedForDeployment(deviceId, binding.deploymentId())) {
            return CompletableFuture.completedFuture(
                    PlatformRequestService.Outcome.failure(ProtocolErrors.BUSINESS_NOT_ACTIVE));
        }
        return requests.send(deviceId, V2Names.BUSINESS_TRIGGER, Map.of("token", token));
    }

    // ── 上行事件 ────────────────────────────────────────────────────────────

    /**
     * 处理终端的业务交互上报。
     *
     * <p>只信任平台自己签发的 token，不接受终端自造的 token；解析出的触发源、部署 ID 与 flow key
     * 供业务层恢复上下文。</p>
     *
     * @return 是否成功受理
     */
    public boolean handleInteractionReport(String deviceId, String token) {
        Optional<InteractionToken> resolved = tokenService.resolveReport(token);
        if (resolved.isEmpty()) {
            log.warn("收到未登记的业务上报 token，已丢弃: device={}, token={}", deviceId, mask(token));
            return false;
        }
        InteractionToken ref = resolved.get();
        if (!ref.deviceId().equals(deviceId)) {
            log.warn("业务上报 token 与来源设备不匹配，已丢弃: device={}, tokenDevice={}",
                    deviceId, ref.deviceId());
            return false;
        }
        if (!confirmedForDeployment(deviceId, ref.deploymentId())) {
            log.warn("部署未确认在设备生效，业务上报已丢弃: device={}, deployment={}, triggerId={}",
                    deviceId, ref.deploymentId(), ref.triggerId());
            return false;
        }
        BusinessInteraction interaction = new BusinessInteraction(deviceId, token, ref.triggerId(),
                ref.deploymentId(), ref.flowKey(), Instant.now());
        eventPublisher.publishEvent(interaction);
        log.debug("业务交互上报已受理: device={}, triggerId={}, deploymentId={}, flowKey={}",
                deviceId, ref.triggerId(), ref.deploymentId(), ref.flowKey());
        return true;
    }

    // ── 连接接管 ────────────────────────────────────────────────────────────

    /**
     * 连接接管后幂等重发当前完整配置。
     *
     * <p>04§3：不使用 {@code boot_id}，网络重连与终端重启都重新发送完整配置。由于
     * {@code business.scenes.replace} 不等于 {@code business.reset}，重连恢复不会停止其他实例运行的动作。</p>
     */
    public void resendIfActive(String deviceId) {
        activeStateOrRestore(deviceId);
        Map<String, ActiveBusinessState> states = activeInstancesByDevice.get(deviceId);
        if (states == null || states.isEmpty()) {
            log.debug("设备当前无生效业务配置，接管后无需重发: device={}", deviceId);
            return;
        }
        if (!capabilities.businessAllowed(deviceId)) {
            log.info("设备能力尚未同步，暂缓重发业务配置: device={}", deviceId);
            return;
        }
        List<String> order = instanceInstallOrderByDevice.getOrDefault(deviceId, List.copyOf(states.keySet()));
        sendProjection(deviceId, states, order).whenComplete((outcome, error) -> {
            boolean ok = error == null && outcome != null && outcome.ok();
            String reason = error != null ? error.getMessage() : outcome == null ? "empty_result" : outcome.error();
            states.replaceAll((id, state) -> new ActiveBusinessState(state.config(), state.appliedAt(), ok, id));
            ActiveBusinessState primary = activeByDevice.get(deviceId);
            if (primary != null) activeByDevice.put(deviceId, states.get(primary.instanceId()));
            states.keySet().forEach(id -> eventPublisher.publishEvent(
                    new BusinessInstanceSyncEvent(deviceId, id, ok, reason)));
        });
    }

    // ── 查询 ────────────────────────────────────────────────────────────────

    /**
     * 取该设备的生效状态，内存未命中时**回落**到持久化的部署记录。
     *
     * <p>这是"平台重启"唯一的补救点。冷启动后内存必然为空，而设备重连时会照常握手成功、平台照常
     * 显示在线——如果这里直接返回空，现象就是"一切正常但按键没反应"，甚至比彻底连不上更难查。</p>
     *
     * <p>回落取回的是**当时固化的那一份**（含冻结的 token），不重新准备：设备手里的 token 与本地
     * 响应序列是部署那一刻定下的，重新准备等于换了一把钥匙再让设备用旧锁。</p>
     *
     * <p>命中后写回内存，并把版本号水位抬到恢复值之上，避免新签发的版本号与设备侧已知的撞号。</p>
     */
    private ActiveBusinessState activeStateOrRestore(String deviceId) {
        ActiveBusinessState cached = activeByDevice.get(deviceId);
        if (cached != null) {
            return cached;
        }
        if (deviceId == null || restoredConfigs == null) {
            return null;
        }
        List<ActiveBusinessSource.ActiveInstance> restoredInstances = restoredConfigs.activeConfigsOf(deviceId);
        if (restoredInstances.isEmpty()) {
            return null;
        }
        ActiveBusinessState latest = null;
        Map<String, ActiveBusinessState> restoredByInstance = activeInstancesByDevice
                .computeIfAbsent(deviceId, ignored -> new ConcurrentHashMap<>());
        List<String> installOrder = instanceInstallOrderByDevice.computeIfAbsent(deviceId,
                ignored -> new java.util.concurrent.CopyOnWriteArrayList<>());
        for (ActiveBusinessSource.ActiveInstance restoredInstance : restoredInstances) {
            BusinessConfig restored = restoredInstance.config();
            if (restored.isEmpty() && restored.hasNoScenes()) continue;
            versionSequence.updateAndGet(current -> Math.max(current, restored.configVersion()));
            ActiveBusinessState state = new ActiveBusinessState(restored, null, false, restoredInstance.instanceId());
            restoredByInstance.put(restoredInstance.instanceId(), state);
            if (!installOrder.contains(restoredInstance.instanceId())) installOrder.add(restoredInstance.instanceId());
            latest = state;
        }
        if (latest == null) return null;
        activeByDevice.putIfAbsent(deviceId, latest);
        log.info("业务实例已从部署记录恢复: device={}, instances={}", deviceId, restoredByInstance.size());
        return activeByDevice.get(deviceId);
    }

    private boolean confirmedForDeployment(String deviceId, String deploymentId) {
        if (deploymentId == null || deploymentId.isBlank()) {
            return activeStateOrRestore(deviceId) != null;
        }
        ActiveBusinessState state = activeInstancesByDevice
                .getOrDefault(deviceId, Map.of()).get(deploymentId);
        return state != null && state.confirmedByDevice();
    }

    public Optional<ActiveBusinessState> activeState(String deviceId) {
        return Optional.ofNullable(activeByDevice.get(deviceId));
    }

    /** Returns the effective config, restoring its frozen deployment snapshot when needed. */
    public Optional<ActiveBusinessState> effectiveState(String deviceId) {
        return Optional.ofNullable(activeStateOrRestore(deviceId));
    }

    /** Full terminal projection across all deployments, in the same order used for scenes.replace. */
    public record EffectiveDeviceState(BusinessConfig config, String primaryInstanceId, int instanceCount,
                                       Instant appliedAt, boolean confirmedByDevice) { }

    public Optional<EffectiveDeviceState> effectiveDeviceState(String deviceId) {
        ActiveBusinessState primary = activeStateOrRestore(deviceId);
        if (primary == null) return Optional.empty();
        Map<String, ActiveBusinessState> states = new LinkedHashMap<>(
                activeInstancesByDevice.getOrDefault(deviceId, Map.of()));
        List<String> order = List.copyOf(instanceInstallOrderByDevice.getOrDefault(deviceId, List.of()));
        if (states.isEmpty()) return Optional.empty();
        BusinessConfig projection = DeviceBusinessProjection.compose(deviceId, states, order);
        Instant appliedAt = states.values().stream().map(ActiveBusinessState::appliedAt)
                .filter(java.util.Objects::nonNull).max(Instant::compareTo).orElse(null);
        boolean confirmed = states.values().stream().allMatch(ActiveBusinessState::confirmedByDevice);
        return Optional.of(new EffectiveDeviceState(projection, primary.instanceId(), states.size(),
                appliedAt, confirmed));
    }

    public boolean hasActiveBusiness(String deviceId) {
        return activeByDevice.containsKey(deviceId);
    }

    /** 平台侧彻底遗忘该设备（设备注销时使用）。 */
    public void forget(String deviceId) {
        tokenService.revokeAllOfDevice(deviceId);
        activeByDevice.remove(deviceId);
        activeInstancesByDevice.remove(deviceId);
        instanceInstallOrderByDevice.remove(deviceId);
        eventPublisher.publishEvent(new BusinessClearedEvent(
                deviceId, BusinessClearedEvent.Reason.DEVICE_FORGOTTEN));
    }

    public int activeDeviceCount() {
        return activeByDevice.size();
    }

    private static String mask(String token) {
        if (token == null || token.length() <= 6) {
            return "***";
        }
        return token.substring(0, 6) + "***";
    }

    /** 便于测试与调试：当前配置上限。 */
    public int maxScenes() {
        return properties.getMaxScenes();
    }

    public int maxBindingsPerScene() {
        return properties.getMaxBindingsPerScene();
    }
}
