package com.zwbd.agentnexus.sdui.v2.business;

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
 * business.scenes.replace 全量原子替换声明式配置，不隐含 reset，不停止已运行的持续动作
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
    public record ActiveBusinessState(BusinessConfig config, Instant appliedAt) {}

    /** 准备阶段结果：已注入 token 与版本号的配置，以及本次新签发的 token。 */
    public record Prepared(BusinessConfig config, List<String> issuedTokens) {}

    private final CapabilityRegistryV2 capabilities;
    private final BusinessConfigValidator validator;
    private final InteractionTokenService tokenService;
    private final PlatformRequestService requests;
    private final V2ProtocolProperties properties;
    private final ApplicationEventPublisher eventPublisher;
    private final ActiveBusinessSource restoredConfigs;

    private final Map<String, ActiveBusinessState> activeByDevice = new ConcurrentHashMap<>();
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
                bindings.add(prepareBinding(deviceId, scene.id(), binding, issued, deploymentId, sceneFlowKey));
            }
            scenes.add(scene.withBindings(bindings));
        }

        return new Prepared(draft.withScenes(scenes).withVersion(version), issued);
    }

    private TriggerBinding prepareBinding(String deviceId, String sceneId, TriggerBinding binding,
                                          List<String> issued) {
        return prepareBinding(deviceId, sceneId, binding, issued, null, null);
    }

    private TriggerBinding prepareBinding(String deviceId, String sceneId, TriggerBinding binding,
                                          List<String> issued, String deploymentId, String flowKey) {
        TriggerSource source = binding.source() != null
                ? binding.source()
                : TriggerSource.infer(binding.triggerId());
        // 业务侧给定了上下文引用就用它（工作流部署写入 wf:<workflowId>:<triggerNodeId>），
        // 否则退化成只标识绑定的形式，供非工作流场景关联日志。带上规则组是因为
        // 云端 triggerId 是常量 "platform.trigger"，只靠它无法区分同一设备的多个绑定。
        String contextRef = binding.hasContext()
                ? binding.contextRef()
                : "binding:" + sceneId + "/" + binding.triggerId();

        String triggerToken = binding.token();
        if (source == TriggerSource.PLATFORM && (triggerToken == null || triggerToken.isBlank())) {
            triggerToken = tokenService.issueTriggerToken(deviceId, binding.triggerId(), contextRef);
            issued.add(triggerToken);
        }

        List<ResponseStep> steps = new ArrayList<>(binding.responses().size());
        for (ResponseStep step : binding.responses()) {
            if (!V2Names.ACTION_PLATFORM_REPORT.equals(step.action())) {
                steps.add(step);
                continue;
            }
            Map<String, Object> params = new LinkedHashMap<>(step.params());
            Object existing = params.get("token");
            if (existing == null || String.valueOf(existing).isBlank()) {
                String reportToken = tokenService.issue(InteractionToken.Domain.REPORT, deviceId,
                        binding.triggerId(), contextRef, deploymentId, flowKey);
                params.put("token", reportToken);
                issued.add(reportToken);
            }
            steps.add(step.withParams(params));
        }

        return new TriggerBinding(binding.triggerId(), source, triggerToken, steps, binding.contextRef());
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
        return requests.send(deviceId, V2Names.BUSINESS_SCENES_REPLACE, config.toWireBody())
                .thenApply(outcome -> {
                    if (outcome.ok()) {
                        tokenService.retainOnly(deviceId, prepared.issuedTokens());
                        activeByDevice.put(deviceId, new ActiveBusinessState(config, Instant.now()));
                        log.info("业务配置已生效: device={}, version={}, scenes={}, bindings={}, issuedTokens={}",
                                deviceId, config.configVersion(), config.scenes().size(),
                                config.bindingCount(), prepared.issuedTokens().size());
                        // 指南 §5.1：每次全量替换都会取消当前激活组，平台必须通过下一次主视图下发
                        // 重新选择 scene_id。这里只广播"规则已换"，重推由掌握当前视图的一侧执行。
                        eventPublisher.publishEvent(new BusinessScenesAppliedEvent(
                                deviceId, config.configVersion(), sceneIdsOf(config)));
                    } else {
                        tokenService.revokeAll(prepared.issuedTokens());
                        log.warn("业务配置下发失败，本地状态未改变: device={}, error={}", deviceId, outcome.error());
                    }
                    return outcome;
                });
    }

    private static List<String> sceneIdsOf(BusinessConfig config) {
        return config.scenes().stream().map(BusinessScene::id).toList();
    }

    /**
     * 清理业务运行状态。
     *
     * <p>01§6.1 明确该操作**不**清理网络连接、设备身份、配网、电源、系统诊断和缓存资源等
     * 系统基础状态。因此这里只撤销本设备业务 token 并移除业务配置。</p>
     */
    public CompletableFuture<PlatformRequestService.Outcome> reset(String deviceId) {
        return requests.send(deviceId, V2Names.BUSINESS_RESET, Map.of())
                .thenApply(outcome -> {
                    if (outcome.ok()) {
                        List<String> revoked = tokenService.revokeAllOfDevice(deviceId);
                        activeByDevice.remove(deviceId);
                        eventPublisher.publishEvent(new BusinessClearedEvent(
                                deviceId, BusinessClearedEvent.Reason.RESET_REQUESTED));
                        log.info("业务已清理并进入无活动业务状态: device={}, revokedTokens={}",
                                deviceId, revoked.size());
                    } else {
                        log.warn("业务清理失败，保留本地状态: device={}, error={}", deviceId, outcome.error());
                    }
                    return outcome;
                });
    }

    /**
     * 业务切换：{@code business.reset → business.scenes.replace}。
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
        ActiveBusinessState state = activeStateOrRestore(deviceId);
        if (state == null) {
            return CompletableFuture.completedFuture(
                    PlatformRequestService.Outcome.failure(ProtocolErrors.BUSINESS_NOT_ACTIVE));
        }
        if (tokenService.resolveTrigger(token).isEmpty() || state.config().findBindingByToken(token) == null) {
            return CompletableFuture.completedFuture(
                    PlatformRequestService.Outcome.failure(ProtocolErrors.BINDING_NOT_FOUND));
        }
        return requests.send(deviceId, V2Names.BUSINESS_TRIGGER, Map.of("token", token));
    }

    // ── 上行事件 ────────────────────────────────────────────────────────────

    /**
     * 处理终端的业务交互上报。
     *
     * <p>只信任平台自己签发的 token，不接受终端自造的 token；解析出的 {@code triggerId} 与
     * {@code contextRef} 供业务层恢复上下文。</p>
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
        if (activeStateOrRestore(deviceId) == null) {
            log.warn("当前无活动业务，业务上报已丢弃: device={}, triggerId={}", deviceId, ref.triggerId());
            return false;
        }
        BusinessInteraction interaction =
                new BusinessInteraction(deviceId, token, ref.triggerId(), ref.contextRef(), Instant.now());
        eventPublisher.publishEvent(interaction);
        log.info("业务交互上报已受理: device={}, triggerId={}, contextRef={}",
                deviceId, ref.triggerId(), ref.contextRef());
        return true;
    }

    // ── 连接接管 ────────────────────────────────────────────────────────────

    /**
     * 连接接管后幂等重发当前完整配置。
     *
     * <p>04§3：不使用 {@code boot_id}，网络重连与终端重启都重新发送完整配置。由于
     * {@code business.scenes.replace} 不等于 {@code business.reset}，重新下发不会停止终端仍在运行的持续动作。</p>
     */
    public void resendIfActive(String deviceId) {
        ActiveBusinessState state = activeStateOrRestore(deviceId);
        if (state == null) {
            log.debug("设备当前无生效业务配置，接管后无需重发: device={}", deviceId);
            return;
        }
        if (!capabilities.businessAllowed(deviceId)) {
            log.info("设备能力尚未同步，暂缓重发业务配置: device={}", deviceId);
            return;
        }
        requests.send(deviceId, V2Names.BUSINESS_SCENES_REPLACE, state.config().toWireBody())
                .thenAccept(outcome -> {
                    if (!outcome.ok()) {
                        log.warn("接管后业务配置重发失败: device={}, version={}, error={}",
                                deviceId, state.config().configVersion(), outcome.error());
                        return;
                    }
                    log.info("接管后业务配置重发成功: device={}, version={}",
                            deviceId, state.config().configVersion());
                    // 规则重发后必须重推视图：scenes.replace 会取消终端当前激活组（指南 §5.1），
                    // 而规则组只能随视图下发原子生效（§5.2）。重连重投影（R17 / M9）要求"视图与规则组
                    // 一起重新投影"——只重发规则会让设备"界面在、按键不响应"。这里广播与 applyPrepared
                    // 同款事件，让 SceneActivationListener 重推当前主视图快照（异步，不阻塞消息线程）。
                    eventPublisher.publishEvent(new BusinessScenesAppliedEvent(
                            deviceId, state.config().configVersion(), sceneIdsOf(state.config())));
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
        BusinessConfig restored = restoredConfigs.activeConfigOf(deviceId).orElse(null);
        if (restored == null) {
            return null;
        }
        if (restored.isEmpty() && restored.hasNoScenes()) {
            // 固化内容为空：设备侧没有可执行规则，恢复它只会把"无活动业务"伪装成"有活动业务"
            log.info("部署记录固化的业务配置为空，不恢复活动状态: device={}", deviceId);
            return null;
        }
        versionSequence.updateAndGet(current -> Math.max(current, restored.configVersion()));
        ActiveBusinessState restoredState = new ActiveBusinessState(restored, Instant.now());
        ActiveBusinessState existing = activeByDevice.putIfAbsent(deviceId, restoredState);
        log.info("业务配置已从部署记录恢复: device={}, version={}, scenes={}, bindings={}",
                deviceId, restored.configVersion(), restored.scenes().size(), restored.bindingCount());
        return existing != null ? existing : restoredState;
    }

    public Optional<ActiveBusinessState> activeState(String deviceId) {
        return Optional.ofNullable(activeByDevice.get(deviceId));
    }

    public boolean hasActiveBusiness(String deviceId) {
        return activeByDevice.containsKey(deviceId);
    }

    /** 平台侧彻底遗忘该设备（设备注销时使用）。 */
    public void forget(String deviceId) {
        tokenService.revokeAllOfDevice(deviceId);
        activeByDevice.remove(deviceId);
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
