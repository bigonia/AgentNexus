package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.debug.DebugArtifactStore;
import com.zwbd.agentnexus.sdui.debug.DebugSessionHandle;
import com.zwbd.agentnexus.sdui.debug.DebugSessionService;
import com.zwbd.agentnexus.sdui.orchestration.compile.SceneCompiler;
import com.zwbd.agentnexus.sdui.orchestration.contract.ActionCatalogService;
import com.zwbd.agentnexus.sdui.orchestration.contract.ActionContract;
import com.zwbd.agentnexus.sdui.orchestration.contract.ContractEntry;
import com.zwbd.agentnexus.sdui.orchestration.contract.ProviderRegistry;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentService;
import com.zwbd.agentnexus.sdui.orchestration.runtime.FlowRuntimeService;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinitionCodec;
import com.zwbd.agentnexus.sdui.orchestration.model.ConfigProblem;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.store.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.orchestration.store.BusinessDefinitionStore;
import com.zwbd.agentnexus.sdui.orchestration.store.BusinessRunStore;
import com.zwbd.agentnexus.sdui.orchestration.trigger.DeploymentFreezeService;
import com.zwbd.agentnexus.sdui.orchestration.trigger.FreezeOutcome;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerCatalog;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerPlanCodec;
import com.zwbd.agentnexus.sdui.orchestration.ui.ScreenPlan;
import com.zwbd.agentnexus.sdui.orchestration.ui.UiCatalog;
import com.zwbd.agentnexus.sdui.orchestration.validate.BusinessConfigChecker;
import com.zwbd.agentnexus.sdui.section.SectionTypeCatalog;
import com.zwbd.agentnexus.sdui.v2.business.ResponseStep;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import com.zwbd.agentnexus.sdui.v2.debug.DebugStreamHub;
import com.zwbd.agentnexus.sdui.v2.debug.PlatformRequestDispatcher;
import com.zwbd.agentnexus.sdui.v2.display.DisplayCommandService;
import com.zwbd.agentnexus.sdui.v2.display.DisplaySessionService;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.v2.display.ScreenOwnershipStore;
import com.zwbd.agentnexus.sdui.v2.display.SectionViewResolver;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 调试域 API。
 *
 * <p>绕过工作流，直接对设备下达 v2 请求。它<b>不是第二条业务通道</b>：请求经同一个
 * {@link PlatformRequestDispatcher} 走同一条出站路径与同一套状态机，因此调试的结论对业务成立。</p>
 *
 * <p>这里不会出现"平台自己处理"的动作分支。终端只在能力 Schema 里声明 {@code binding} 的动作，
 * 平台发不出请求，接口会如实返回 {@code unsupported}，而不是伪造一条下行。</p>
 *
 * <p>管理面边界见 {@code docs/sdui/PLATFORM_REFACTOR.md} §3；端点明细以本控制器和 OpenAPI 为准。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/sdui/debug")
@RequiredArgsConstructor
public class DebugController {

    private final PlatformRequestDispatcher dispatcher;
    private final CapabilityQueryService capabilities;
    private final DisplaySessionService displaySessions;
    private final DisplayCommandService displayCommands;
    private final SectionViewResolver sectionViews;
    private final DebugStreamHub streamHub;
    private final DebugSessionService sessionService;
    private final DebugArtifactStore artifactStore;
    private final BusinessDefinitionStore definitionStore;
    private final DeploymentFreezeService freezeService;
    private final PrimaryViewPublisher primaryViewPublisher;
    private final ScreenOwnershipStore screenOwnership;
    private final SectionTypeCatalog sectionTypes;
    private final BusinessConfigChecker configValidator;
    private final FlowRuntimeService flowRuntime;
    private final BusinessDeploymentStore deploymentStore;
    private final ActionCatalogService actionCatalog;
    private final ProviderRegistry providers;
    private final DeploymentService deploymentService;
    private final BusinessRunStore runStore;

    // ── 请求下发 ──

    /** 下达一次 v2 请求：{@code {name, params}}。 */
    @PostMapping("/{deviceId}/request")
    public ApiResponse<PlatformRequestDispatcher.Result> request(@PathVariable String deviceId,
                                                               @RequestBody Map<String, Object> body) {
        String name = body.get("name") instanceof String s ? s : null;
        @SuppressWarnings("unchecked")
        Map<String, Object> params = body.get("params") instanceof Map<?, ?> map
                ? (Map<String, Object>) map : Map.of();
        return ApiResponse.ok(dispatcher.dispatch(deviceId, name, params));
    }

    /** 下发主视图：{@code {mode: section|image|canvas, ...}}。v2 只有完整替换，没有增量 Patch。 */
    @PostMapping("/{deviceId}/view")
    public ApiResponse<PlatformRequestDispatcher.Result> publishView(@PathVariable String deviceId,
                                                                    @RequestBody Map<String, Object> body) {
        PlatformRequestDispatcher.Result result = dispatcher.publishView(deviceId, body);
        if (result.ok()) {
            // 调试员手动替换屏幕后，不能继续显示上一份业务的归属。
            screenOwnership.clear(deviceId);
        }
        return ApiResponse.ok(result);
    }

    /**
     * 当前显示会话状态：模式、已收字节、拒帧数，以及**平台侧记住的主视图快照**。
     *
     * <p>最后一项是外部可观测面：{@code primaryView.section} 是平台最后一次下发的完整 Section，
     * {@code primaryView.sceneId} 是那块界面上生效的规则组；{@code screenOwnership} 记录最近触发的
     * 业务、环节和时间，独立于 Section 快照，因此切到 Image / Canvas 后仍可查询。数据来自持久化记录，
     * 因此"平台重启后这条还能读出来"本身就是 R25 的证据——不然"重启后接着推"根本无从验证。</p>
     */
    @GetMapping("/{deviceId}/view/state")
    public ApiResponse<Map<String, Object>> viewState(@PathVariable String deviceId) {
        DisplaySessionService.DeviceDisplayState state = displaySessions.snapshot(deviceId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deviceId", deviceId);
        result.put("online", capabilities.online(deviceId));
        result.put("mode", state.mode() == null ? null : state.mode().name().toLowerCase());
        result.put("imageBytesReceived", state.imageBytesReceived());
        result.put("canvasFramesReceived", state.canvasFramesReceived());
        result.put("canvasFramesRejected", state.canvasFramesRejected());
        displaySessions.imageSpec(deviceId).ifPresent(spec -> result.put("imageSpec", Map.of(
                "width", spec.width(), "height", spec.height(),
                "paletteSize", spec.paletteSize(), "expectedBytes", spec.expectedBytes())));
        displaySessions.canvasSpec(deviceId).ifPresent(spec -> result.put("canvasSpec", Map.of(
                "width", spec.width(), "height", spec.height(),
                "paletteSize", spec.paletteSize(), "maxFps", spec.maxFps() == null ? 0 : spec.maxFps())));
        result.put("primaryView", sectionViews.snapshot(deviceId)
                .map(snapshot -> {
                    Map<String, Object> view = new LinkedHashMap<>();
                    view.put("section", snapshot.section());
                    view.put("sceneId", snapshot.sceneId());
                    return view;
                })
                .orElse(null));
        result.put("screenOwnership", screenOwnership.find(deviceId)
                .map(owner -> Map.of(
                        "businessId", owner.businessId(),
                        "deploymentId", owner.deploymentId(),
                        "businessVersion", owner.businessVersion(),
                        "flowKey", owner.flowKey(),
                        "triggerSource", owner.triggerSource() == null ? "" : owner.triggerSource(),
                        "triggeredAt", owner.triggeredAt()))
                .orElse(null));
        return ApiResponse.ok(result);
    }

    /** 清空显示会话，不向设备下发任何东西。 */
    @DeleteMapping("/{deviceId}/view/state")
    public ApiResponse<Map<String, Object>> clearViewState(@PathVariable String deviceId) {
        displayCommands.clear(deviceId);
        return viewState(deviceId);
    }

    /**
     * 按平台记住的主视图快照**再推一次**（M3：「沿用当前」在平台侧的落点）。
     *
     * <p>语义分两处，缺一不可：快照是**落库**的（R9），所以平台重启、设备离线之后它还在；
     * "再推一次"必须真的下发，所以设备离线时会如实失败——**不排队**（R17）。
     * 因此这个端点可以用来验证"离线 / 重启后仍能接着推"：离线时它返回失败但快照仍在，
     * 上线后再调一次就成功。</p>
     *
     * <p>它与 {@code view/state} 配合构成"快照在不在"与"能不能推出去"两个可分别观测的事实。</p>
     */
    @PostMapping("/{deviceId}/view/republish")
    public ApiResponse<Map<String, Object>> republishView(@PathVariable String deviceId) {
        PlatformRequestService.Outcome outcome = primaryViewPublisher.republish(deviceId).join();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("deviceId", deviceId);
        data.put("online", capabilities.online(deviceId));
        data.put("published", outcome.ok());
        data.put("error", outcome.error());
        data.put("sceneId", primaryViewPublisher.currentSceneId(deviceId).orElse(null));
        data.put("hasSnapshot", sectionViews.snapshot(deviceId).isPresent());
        return ApiResponse.ok(data);
    }

    // ── 请求目录与历史 ──

    /** 可下达的请求目录：设备 Schema 中声明了 {@code usableIn=request} 的动作。 */
    @GetMapping("/{deviceId}/requests")
    public ApiResponse<Map<String, Object>> availableRequests(@PathVariable String deviceId) {
        List<Map<String, Object>> requestable = capabilities.actions(deviceId).stream()
                .filter(action -> Boolean.TRUE.equals(action.get("usableInRequest")))
                .toList();
        List<Map<String, Object>> bindingOnly = capabilities.actions(deviceId).stream()
                .filter(action -> Boolean.TRUE.equals(action.get("usableInBinding")))
                .filter(action -> !Boolean.TRUE.equals(action.get("usableInRequest")))
                .map(action -> Map.<String, Object>of(
                        "name", action.get("name"),
                        "reason", "只声明可用于本地响应序列，平台发不出请求"))
                .toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deviceId", deviceId);
        result.put("online", capabilities.online(deviceId));
        result.put("requests", requestable);
        result.put("bindingOnly", bindingOnly);
        return ApiResponse.ok(result);
    }

    /** 调试下达的请求历史（内存环形缓冲，最新在前）。 */
    @GetMapping("/{deviceId}/requests/history")
    public ApiResponse<Map<String, Object>> requestHistory(@PathVariable String deviceId,
                                                          @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(Map.of(
                "deviceId", deviceId,
                "history", streamHub.journal(deviceId, limit)));
    }

    /** 单条请求详情。 */
    @GetMapping("/{deviceId}/requests/{requestId}")
    public ApiResponse<Map<String, Object>> requestDetail(@PathVariable String deviceId,
                                                          @PathVariable String requestId) {
        return streamHub.entry(deviceId, requestId)
                .map(ApiResponse::ok)
                .orElseGet(() -> ApiResponse.error(40400, "request not found: " + requestId));
    }

    /** 请求结果 SSE。 */
    @GetMapping(value = "/{deviceId}/requests/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter requestStream(@PathVariable String deviceId) {
        return streamHub.subscribeRequests(deviceId);
    }

    /** 终端事件 SSE：交互上报、业务清理、连接接管。 */
    @GetMapping(value = "/{deviceId}/events/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter eventStream(@PathVariable String deviceId) {
        return streamHub.subscribeEvents(deviceId);
    }

    // ── 调试会话 ──

    @GetMapping("/{deviceId}/sessions")
    public ApiResponse<Map<String, Object>> listSessions(@PathVariable String deviceId) {
        List<Map<String, Object>> items = sessionService.listSessions(deviceId).stream()
                .map(this::sessionToMap)
                .toList();
        return ApiResponse.ok(Map.of(
                "deviceId", deviceId,
                "online", capabilities.online(deviceId),
                "sessions", items));
    }

    @GetMapping("/{deviceId}/sessions/{sessionId}")
    public ApiResponse<Map<String, Object>> getSession(@PathVariable String deviceId,
                                                       @PathVariable String sessionId) {
        return sessionService.getSession(deviceId, sessionId)
                .map(s -> ApiResponse.ok(sessionToMap(s)))
                .orElse(ApiResponse.error(40400, "session not found: " + sessionId));
    }

    // ── 调试产物 ──

    @GetMapping("/{deviceId}/artifacts/{artifactId}")
    public ApiResponse<Map<String, Object>> getArtifact(@PathVariable String deviceId,
                                                        @PathVariable String artifactId) {
        Optional<DebugArtifactStore.Artifact> opt = artifactStore.get(deviceId, artifactId);
        if (opt.isEmpty()) {
            return ApiResponse.error(40400, "artifact not found: " + artifactId);
        }
        DebugArtifactStore.Artifact a = opt.get();
        Map<String, Object> data = new LinkedHashMap<>(a.metadata());
        data.put("deviceId", deviceId);
        data.put("artifactId", a.artifactId());
        data.put("type", a.type());
        data.put("mimeType", a.mimeType());
        data.put("blobBytes", a.blob() != null ? a.blob().length : 0);
        data.put("createdAt", a.createdAt());
        data.put("createdAtIso", Instant.ofEpochMilli(a.createdAt()).toString());
        return ApiResponse.ok(data);
    }

    @GetMapping("/{deviceId}/artifacts/{artifactId}/blob")
    public ResponseEntity<byte[]> getArtifactBlob(@PathVariable String deviceId,
                                                   @PathVariable String artifactId) {
        Optional<DebugArtifactStore.Artifact> opt = artifactStore.get(deviceId, artifactId);
        if (opt.isEmpty() || opt.get().blob() == null) {
            return ResponseEntity.notFound().build();
        }
        DebugArtifactStore.Artifact a = opt.get();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(a.mimeType()));
        headers.setContentDispositionFormData("inline", deviceId + "-" + artifactId);
        headers.setContentLength(a.blob().length);
        return ResponseEntity.ok().headers(headers).body(a.blob());
    }

    // ── 业务定义（环节模型）──

    /**
     * 保存一份业务定义（整体覆盖），产生**新版本**。
     *
     * <p>这是 M10 编辑器接口的最小切片：编辑器的"保存"就是把整份配置交上来。
     * 放在调试域是因为**保存不校验**——契约校验属于 M4，编辑器接口需要先把校验结果连同位置
     * 一起返回，那是另一套形状。这里只暴露存储层语义（版本自增、旧版本留档），
     * 供"部署冻结"这条不变量被外部验证。</p>
     *
     * <p>body 就是配置本身（同 §14 的形态），不带外层包装。</p>
     */
    @PutMapping("/business-definitions/{businessId}")
    public ApiResponse<Map<String, Object>> saveBusinessDefinition(
            @PathVariable String businessId,
            @RequestBody Map<String, Object> definition) {
        Map<String, Object> config = new LinkedHashMap<>(definition);
        // 路径上的 id 是权威：body 里写错时按路径走，否则会出现"存进 A、响应说 B"
        config.put("id", businessId);
        try {
            BusinessDefinitionStore.Stored stored =
                    definitionStore.save(BusinessDefinitionCodec.fromMap(config), "api");
            Map<String, Object> data = definitionSummary(stored);
            data.put("definition", BusinessDefinitionCodec.toMap(stored.definition()));
            return ApiResponse.ok(data);
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40000, "配置无法解析: " + e.getMessage());
        }
    }

    /** 全部业务定义的当前版本概览。 */
    @GetMapping("/business-definitions")
    public ApiResponse<List<Map<String, Object>>> listBusinessDefinitions() {
        List<Map<String, Object>> items = new ArrayList<>();
        for (BusinessDefinitionStore.Stored stored : definitionStore.list()) {
            items.add(definitionSummary(stored));
        }
        return ApiResponse.ok(items);
    }

    /** 一份业务定义的当前版本。 */
    @GetMapping("/business-definitions/{businessId}")
    public ApiResponse<Map<String, Object>> getBusinessDefinition(@PathVariable String businessId) {
        return definitionStore.find(businessId)
                .map(stored -> {
                    Map<String, Object> data = definitionSummary(stored);
                    data.put("definition", BusinessDefinitionCodec.toMap(stored.definition()));
                    return ApiResponse.ok(data);
                })
                .orElseGet(() -> ApiResponse.error(40400, "business definition not found: " + businessId));
    }

    /**
     * 冻结一份业务定义（M2.3）：编译触发器目录 → 建立部署记录 → 签发对外凭据 → 激活首个环节。
     *
     * <p>body：{@code {"localDeviceId": "...", "targetDeviceId": "..."}}。</p>
     *
     * <p><b>它不向终端下发任何东西。</b>冻结与部署是两件事（见 {@code DeploymentFreezeService}）：
     * 设备离线时配置推不下去，但"这一版被冻结了"仍然是事实，之后上线手动重试要用它。
     * 终端侧的下发与主视图推送归 M5。</p>
     *
     * <p>它落在调试域而不是产品域，理由与迁移端点一样：这是一条**用于验证的入口**，
     * 产品侧装上业务走 M8 的部署接口。放在这里的好处是它能用同一套"外部调用即可复现"的方式验证，
     * 且不占用产品接口的形状——M8 落地时不必为了"兼容一个只有调试台在用的契约"而妥协。</p>
     */
    @PostMapping("/business-definitions/{businessId}/freeze")
    public ApiResponse<Object> freezeBusinessDefinition(
            @PathVariable String businessId,
            @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> payload = body == null ? Map.of() : body;
        String localDeviceId = asText(payload.get("localDeviceId"));
        String targetDeviceId = asText(payload.get("targetDeviceId"));
        FreezeOutcome outcome = freezeService.freeze(businessId, localDeviceId, targetDeviceId);
        if (outcome instanceof FreezeOutcome.Frozen frozen) {
            return ApiResponse.ok(frozen);
        }
        FreezeOutcome.Rejected rejected = (FreezeOutcome.Rejected) outcome;
        return ApiResponse.error(40000, rejected.code() + ": " + rejected.message()
                + (rejected.details().isEmpty() ? "" : " " + rejected.details()));
    }

    /**
     * 部署前预检（M9）：报告"现在部署会怎样"，不改变任何状态。
     *
     * <p>这是 M9 验收标准"部署前能拿到阻塞提示"的对外落点。它把 {@code deploy} 里那些会失败的分支
     * 提前摊开（离线设备会跳过、没有冻结计划的不在范围），让调用方在真正点部署之前就知道结果——
     * 与 {@code validate}（配置期校验）互补：validate 回答"配置本身合不合法"，这里回答"现在能不能装上"。</p>
     */
    @GetMapping("/deployments/{deploymentId}/preflight")
    public ApiResponse<Map<String, Object>> preflightDeployment(@PathVariable String deploymentId) {
        try {
            DeploymentService.PreflightResult result = deploymentService.preflight(deploymentId);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("deploymentId", result.deploymentId());
            data.put("deployable", result.deployable());
            data.put("blocked", result.blocked());
            data.put("blocks", result.blocks());
            data.put("devices", result.devices().stream()
                    .map(device -> {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("deviceId", device.deviceId());
                        item.put("role", device.role());
                        item.put("online", device.online());
                        item.put("willDeploy", device.willDeploy());
                        item.put("blockingReason", device.blockingReason());
                        return item;
                    })
                    .toList());
            return ApiResponse.ok(data);
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40400, e.getMessage());
        }
    }

    /**
     * 部署下发（M8）：把一份**已冻结**的部署记录推给它涉及的每台设备。
     *
     * <p>这是"冻结"之后的那一步（见 {@code DeploymentFreezeService}：冻结只落库、不碰终端）。
     * 本端点对部署记录里的每台设备：从冻结计划还原规则组草稿 → 注入 token（上报 token 带
     * {@code deploymentId} + {@code flowKey}）→ {@code business.scenes.replace} 下发 → 推初始界面
     * 并激活首个 scene。设备离线时跳过并记 {@code skipped}（R17：不下发、不排队）。</p>
     *
     * <p><b>手动重试</b>：对同一个 deploymentId 再次调用本端点即可——离线设备上线后重调，
     * 就只补那台离线的（已装成功的设备重推同一份冻结计划，是幂等的重推，不是错误）。</p>
     */
    @PostMapping("/deployments/{deploymentId}/deploy")
    public ApiResponse<Map<String, Object>> deployDeployment(@PathVariable String deploymentId) {
        try {
            DeploymentService.DeployResult result = deploymentService.deploy(deploymentId);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("deploymentId", result.deploymentId());
            data.put("online", result.online());
            data.put("offline", result.offline());
            data.put("succeeded", result.succeeded());
            data.put("failed", result.failed());
            data.put("devices", result.devices().values().stream()
                    .map(device -> {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("deviceId", device.deviceId());
                        item.put("role", device.role());
                        item.put("status", device.status());
                        item.put("error", device.error());
                        return item;
                    })
                    .toList());
            return ApiResponse.ok(data);
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40400, e.getMessage());
        }
    }

    /**
     * 部署记录的逐台状态（M8.2）：哪些设备装成、哪些离线未下发、哪些失败及原因。
     *
     * <p>它回答 R17/R19 的"逐台记状态、不回滚"：一台失败不影响其它，这里把每一台的结果摊开，
     * 让"哪台还没装上、为什么"可被外部检查，而不是只给一个笼统的"部署了"。</p>
     */
    @GetMapping("/deployments/{deploymentId}/status")
    public ApiResponse<Map<String, Object>> deploymentStatus(@PathVariable String deploymentId) {
        return deploymentStore.find(deploymentId)
                .map(deployment -> {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("deploymentId", deployment.id());
                    data.put("businessId", deployment.businessId());
                    data.put("businessVersion", deployment.businessVersion());
                    data.put("status", deployment.status());
                    data.put("slotBindings", deployment.slotBindings());
                    data.put("deviceStatuses", deployment.deviceStatuses());
                    data.put("deviceIds", deployment.deviceIds());
                    data.put("deployedAt", deployment.deployedAt());
                    data.put("stoppedAt", deployment.stoppedAt());
                    return ApiResponse.ok(data);
                })
                .orElseGet(() -> ApiResponse.error(40400, "deployment not found: " + deploymentId));
    }

    /**
     * 对外凭证与调用地址导出（M8.5）：把"外部系统怎么调这个业务"一次给全。
     *
     * <p>对外凭据在冻结时已签发（{@code FreezeOutcome.Frozen.credential}），这里把它连同
     * 调用地址模板、业务 id、触发器名一起导出。地址是相对模板（前缀随部署环境而定），
     * 调用方拼上自己的 host 即可。</p>
     */
    @GetMapping("/deployments/{deploymentId}/credential")
    public ApiResponse<Map<String, Object>> deploymentCredential(@PathVariable String deploymentId) {
        return deploymentStore.find(deploymentId)
                .map(deployment -> {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("deploymentId", deployment.id());
                    data.put("businessId", deployment.businessId());
                    data.put("deviceId", deployment.slotBindings().get("local"));
                    data.put("triggers", externalTriggerNames(deployment));
                    data.put("endpoint", "/api/v1/sdui/businesses/" + deployment.businessId()
                            + "/triggers/{triggerName}");
                    // 凭据由 FreezeOutcome 签发并返回给冻结调用方；这里不重复签发（那会造出第二枚
                    // 凭据，而调用方手里那枚才是权威）。调用方若需要凭据，从冻结响应里取。
                    data.put("credentialSource", "freeze-response");
                    return ApiResponse.ok(data);
                })
                .orElseGet(() -> ApiResponse.error(40400, "deployment not found: " + deploymentId));
    }

    /**
     * 执行记录查询（M9）：某设备最近的执行记录，按开始时间倒序。
     *
     * <p>这是 R18 那张"简单的执行记录表"的对外交付面——回答"刚才那一下为什么没反应"：
     * 谁、在哪台设备、进了哪个环节、成功还是失败、停在哪一步、什么时候。M9 的验收标准
     * "任一失败交互都能查到环节与停止步骤"靠的就是这个端点：一条 {@code failed} 记录必然带
     * {@code stoppedAtIndex}（R27：失败即中止，所以一定停在某一步）。</p>
     *
     * <p>查询按设备过滤（{@code recentOfDevice}），设备号是租户的来源：以 HTTP 身份查别家设备
     * 的记录会按设备归属过滤，而不是跨租户泄露。</p>
     */
    @GetMapping("/devices/{deviceId}/runs")
    public ApiResponse<Map<String, Object>> deviceRuns(@PathVariable String deviceId,
                                                      @RequestParam(defaultValue = "20") int limit) {
        List<Map<String, Object>> items = runStore.recentOfDevice(deviceId, Math.min(Math.max(limit, 1), 200))
                .stream()
                .map(this::runToMap)
                .toList();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("deviceId", deviceId);
        data.put("count", items.size());
        data.put("runs", items);
        return ApiResponse.ok(data);
    }

    /**
     * 单条执行记录（M9）：按 runId 查一次交互的终态与停止步骤。
     */
    @GetMapping("/runs/{runId}")
    public ApiResponse<Map<String, Object>> getRun(@PathVariable String runId) {
        return runStore.find(runId)
                .map(run -> ApiResponse.ok(runToMap(run)))
                .orElseGet(() -> ApiResponse.error(40400, "run not found: " + runId));
    }

    /**
     * 按幂等键查执行记录（M9）：{@code invocationId} 由"部署 + 设备 + 触发来源 + 幂等键"确定性派生，
     * 查得到即重复（R30 的幂等落点）。这里把"这次交互是否已经开始"这个事实暴露成外部可观测面，
     * 供验证"同一幂等键重复投递不产生重复渲染"。</p>
     */
    @GetMapping("/devices/{deviceId}/runs/by-invocation")
    public ApiResponse<Map<String, Object>> runByInvocation(@PathVariable String deviceId,
                                                            @RequestParam String invocationId) {
        return runStore.findByInvocationId(deviceId, invocationId)
                .map(run -> ApiResponse.ok(runToMap(run)))
                .orElseGet(() -> ApiResponse.error(40400, "run not found for invocation: " + invocationId));
    }

    private Map<String, Object> runToMap(BusinessRunStore.Run run) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("runId", run.id());
        map.put("businessId", run.businessId());
        map.put("deploymentId", run.deploymentId());
        map.put("businessVersion", run.businessVersion());
        map.put("deviceId", run.deviceId());
        map.put("flowKey", run.flowKey());
        map.put("triggerSource", run.triggerSource());
        map.put("invocationId", run.invocationId());
        map.put("status", run.status());
        map.put("stoppedAtIndex", run.stoppedAtIndex());
        map.put("stoppedAtAction", run.stoppedAtAction());
        map.put("error", run.error());
        map.put("stepSummaries", run.stepSummaries());
        map.put("startedAt", run.startedAt() == null ? null : run.startedAt().toString());
        map.put("completedAt", run.completedAt() == null ? null : run.completedAt().toString());
        return map;
    }

    private List<String> externalTriggerNames(BusinessDeploymentStore.Deployment deployment) {
        List<String> names = new ArrayList<>();
        for (String deviceId : deployment.deviceIds()) {
            deployment.planOf(deviceId).ifPresent(plan -> {
                TriggerCatalog catalog = TriggerPlanCodec.fromDevicePlan(deployment.businessId(), plan);
                names.addAll(catalog.externalRoutes().keySet());
            });
        }
        return names.stream().distinct().toList();
    }

    /**
     * 某一版**冻结副本**。
     *
     * <p>部署记录引用的是 {@code (businessId, version)}，运行时只读那一版；这个端点让
     * "当时那一版长什么样"在事后仍可被外部检查——定义被继续编辑不会改变它的答案。</p>
     */
    @GetMapping("/business-definitions/{businessId}/versions/{version}")
    public ApiResponse<Map<String, Object>> getBusinessDefinitionVersion(
            @PathVariable String businessId, @PathVariable int version) {
        return definitionStore.findVersion(businessId, version)
                .map(definition -> {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("businessId", businessId);
                    data.put("version", version);
                    data.put("definition", BusinessDefinitionCodec.toMap(definition));
                    return ApiResponse.ok(data);
                })
                .orElseGet(() -> ApiResponse.error(40400,
                        "business definition version not found: " + businessId + " v" + version));
    }

    /**
     * 界面资源目录（M3.1）：每个界面只出现一份，并标出它被哪些环节引用。
     *
     * <p>"同一界面被多处引用只存一份"本来是个**不可观测**的性质——配置里只有一个 key，
     * 看配置文件看不出它被谁用了。把引用面算出来，这条验收标准才可被外部检查；
     * {@code orphans} 则直接列出没人引用的界面，编辑器资源抽屉要的正是这两样。</p>
     */
    @GetMapping("/business-definitions/{businessId}/uis")
    public ApiResponse<Map<String, Object>> businessUis(@PathVariable String businessId) {
        return definitionStore.find(businessId)
                .map(stored -> {
                    UiCatalog.Compilation compilation = UiCatalog.compile(stored.definition(), sectionTypes);
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("businessId", businessId);
                    data.put("version", stored.version());
                    data.put("problems", compilation.messages());
                    data.put("initialUi", compilation.catalog().initial().map(UiCatalog.UiEntry::key).orElse(null));
                    List<Map<String, Object>> uis = new ArrayList<>();
                    for (UiCatalog.UiEntry entry : compilation.catalog().entries()) {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("key", entry.key());
                        item.put("owner", entry.owner() == null ? null : entry.owner().id());
                        item.put("template", entry.template());
                        item.put("fields", entry.fields());
                        item.put("initial", entry.initial());
                        item.put("referencedBy", entry.referencedBy());
                        uis.add(item);
                    }
                    data.put("uis", uis);
                    data.put("orphans", compilation.catalog().orphans().stream()
                            .map(UiCatalog.UiEntry::key).toList());
                    return ApiResponse.ok(data);
                })
                .orElseGet(() -> ApiResponse.error(40400, "business definition not found: " + businessId));
    }

    /**
     * 每个环节的屏幕声明（M3.2）：{@code reuse}（沿用当前）/ {@code switch}（切到某界面）/ {@code none}（纯平台环节）。
     *
     * <p>"屏幕上是什么"在配置里**不是一个字段**，它由三处推出（设备触发器挂的界面、{@code ui.show} 步骤、
     * 都没有则沿用当前，见 {@code ScreenPlan}）。这个端点把那次推导的结果**暴露出来**，
     * 好让"编辑器上看到屏幕声明"与"编译期会怎么下发"能被逐条对上——否则两者不一致只能靠真机发现。</p>
     */
    @GetMapping("/business-definitions/{businessId}/screens")
    public ApiResponse<Map<String, Object>> businessScreens(@PathVariable String businessId) {
        return definitionStore.find(businessId)
                .map(stored -> {
                    ScreenPlan.Result result = ScreenPlan.compile(stored.definition());
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("businessId", businessId);
                    data.put("version", stored.version());
                    data.put("problems", result.messages());
                    List<Map<String, Object>> screens = new ArrayList<>();
                    for (Map.Entry<String, ScreenPlan.Screen> entry : result.plan().screens().entrySet()) {
                        ScreenPlan.Screen screen = entry.getValue();
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("flowKey", screen.flowKey());
                        item.put("kind", screen.kind().name().toLowerCase(Locale.ROOT));
                        item.put("ui", screen.uiKey());
                        item.put("owner", screen.owner() == null ? null : screen.owner().id());
                        item.put("touchesScreen", screen.touchesScreen());
                        screens.add(item);
                    }
                    data.put("screens", screens);
                    return ApiResponse.ok(data);
                })
                .orElseGet(() -> ApiResponse.error(40400, "business definition not found: " + businessId));
    }

    /**
     * 编译预览（M5）：把一份业务定义按某台设备编译成 scenes + 留在平台的步骤。
     *
     * <p>它回答 M5 验收标准里的两个问题：这台设备该收到什么规则（scenes），以及每个未下沉步骤
     * <b>为什么</b>不下沉（{@code platformSteps[].reason}）。这是"切分"在部署前对外的唯一可观测面——
     * 部署前给一次提示（§15.6）靠的就是它，否则用户只能下发了看终端拒不拒。</p>
     *
     * <p>查询参数：{@code deviceId} 是编译目标设备（决定跨设备步骤的归属与能力 Schema）；
     * {@code role} 是该设备在业务里扮演的槽位（{@code local} / {@code target}，默认 local）。</p>
     */
    @GetMapping("/business-definitions/{businessId}/compile")
    public ApiResponse<Map<String, Object>> compileBusinessDefinition(
            @PathVariable String businessId,
            @RequestParam(required = false) String deviceId,
            @RequestParam(defaultValue = "local") String role) {
        return definitionStore.find(businessId)
                .map(stored -> {
                    DeviceRole targetRole = DeviceRole.fromId(role);
                    CapabilitySchemaV2 schema = deviceId == null
                            ? null : capabilities.schemaOf(deviceId).orElse(null);
                    TriggerCatalog.Compilation catalog = TriggerCatalog.compile(stored.definition());
                    SceneCompiler.Result result =
                            SceneCompiler.compile(stored.definition(), catalog.catalog(), targetRole, schema);
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("businessId", businessId);
                    data.put("version", stored.version());
                    data.put("role", targetRole.id());
                    data.put("deviceId", deviceId);
                    data.put("schemaSynced", schema != null);
                    data.put("sceneCount", result.sceneCount());
                    data.put("bindingCount", result.config().bindingCount());
                    data.put("problems", result.problems().stream().map(ConfigProblem::toMap).toList());
                    data.put("scenes", result.config().scenes().stream()
                            .map(scene -> Map.<String, Object>of(
                                    "id", scene.id(),
                                    "name", scene.name(),
                                    "bindings", scene.bindings().stream()
                                            .map(binding -> Map.<String, Object>of(
                                                    "trigger", binding.wireTrigger(),
                                                    "source", binding.source() == null ? null : binding.source().wire(),
                                                    "responses", binding.responses().stream()
                                                            .map(ResponseStep::toWire).toList()))
                                            .toList()))
                            .toList());
                    data.put("platformSteps", result.platformSteps().stream()
                            .map(step -> {
                                Map<String, Object> map = new LinkedHashMap<>();
                                map.put("kind", step.kind().name().toLowerCase(Locale.ROOT));
                                map.put("flowKey", step.flowKey());
                                map.put("stepIndex", step.stepIndex());
                                // 平台/拒绝形态下 CompileStep.action() 为 null（它只存"下沉的终端动作名"），
                                // 这里回落到原始步骤的动作名，让输出能自描述"是哪一步留了平台"。
                                map.put("action", step.action() != null
                                        ? step.action()
                                        : (step.step() == null ? null : step.step().action()));
                                map.put("reason", step.reason());
                                return map;
                            })
                            .toList());
                    return ApiResponse.ok(data);
                })
                .orElseGet(() -> ApiResponse.error(40400, "business definition not found: " + businessId));
    }

    /**
     * M6 运行时续接（调试域）。
     *
     * <p>直接驱动 {@link FlowRuntimeService} 执行一次续接，供 M6 对拍用 L2 证据验证
     * "冻结计划 → 线性执行平台步骤"这条链路。M6 的完整闭环（上报 token → 恢复上下文）依赖
     * M8 在配置下发时签发 report token；本端点按 {@code deploymentId + deviceId + flowKey}
     * 直接构造上下文，绕开 token 签发这一步，专注验证运行时执行逻辑本身。</p>
     *
     * <p>请求体：{@code {deploymentId, deviceId, flowKey, initialValues?}}。返回续接结果
     * （终态、停在哪一步、每步详情）。</p>
     */
    @PostMapping("/business-interactions/continue")
    public ApiResponse<Map<String, Object>> continueFlow(@RequestBody Map<String, Object> body) {
        String deploymentId = body.get("deploymentId") instanceof String s ? s : null;
        String deviceId = body.get("deviceId") instanceof String s ? s : null;
        String flowKey = body.get("flowKey") instanceof String s ? s : null;
        if (deploymentId == null || deploymentId.isBlank()
                || deviceId == null || deviceId.isBlank()
                || flowKey == null || flowKey.isBlank()) {
            return ApiResponse.error(40000, "deploymentId / deviceId / flowKey 都是必填");
        }
        Optional<BusinessDeploymentStore.Deployment> deployment = deploymentStore.find(deploymentId);
        if (deployment.isEmpty() || !deployment.get().isActive()) {
            return ApiResponse.error(40401, "找不到活动部署: " + deploymentId);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> initialValues = body.get("initialValues") instanceof Map<?, ?> map
                ? (Map<String, Object>) map : Map.of();
        FlowRuntimeService.FlowContext context = new FlowRuntimeService.FlowContext(
                deviceId, deployment.get(), flowKey, null, initialValues, null, null);
        FlowRuntimeService.FlowOutcome outcome = flowRuntime.continueFlow(context);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("deviceId", deviceId);
        data.put("flowKey", flowKey);
        data.put("deploymentId", deploymentId);
        data.put("status", outcome.status());
        data.put("stoppedAtIndex", outcome.stoppedAtIndex());
        data.put("error", outcome.error());
        data.put("stepSummaries", outcome.stepSummaries());
        return ApiResponse.ok(data);
    }

    /**
     * 配置期校验（M4）：一次拿到**全部**问题，每条带位置 + 期望 + 实际 + 怎么改。
     *
     * <p>它是 M4 的对外交付面。"下发前全量本地校验"这条要求必须能被外部检查，否则
     * "平台校验过了"与"终端拒了"之间没有可对账的事实——终端的 {@code invalid_config} /
     * {@code ui_rule_conflict} 都是没有字段细节的单一错误码，定位只能靠这里。</p>
     *
     * <p>查询参数：{@code occupiedLocal} / {@code occupiedTarget} 是**该设备上别的业务已占用的
     * scene 数**，用来做整机记账（§15.7 的"环节一多就挤掉同机其他业务"）。不传即按 0 算，
     * 也就是配置期（还没有真机）的口径；部署前的校验应当把真实的占用量传进来。</p>
     *
     * <p>{@code ok} 只由 **ERROR** 决定：WARNING（孤儿界面、声明了没用上的对端、产出了没引用）
     * 是提醒，不阻止部署。</p>
     */
    @GetMapping("/business-definitions/{businessId}/validate")
    public ApiResponse<Map<String, Object>> validateBusinessDefinition(
            @PathVariable String businessId,
            @RequestParam(defaultValue = "0") int occupiedLocal,
            @RequestParam(defaultValue = "0") int occupiedTarget) {
        return definitionStore.find(businessId)
                .map(stored -> {
                    BusinessConfigChecker.Result result = configValidator.check(stored.definition(),
                            BusinessConfigChecker.Context.withOccupancy(occupiedLocal, occupiedTarget));
                    Map<String, Object> data = new LinkedHashMap<>(result.toMap());
                    data.put("businessId", businessId);
                    data.put("version", stored.version());
                    return ApiResponse.ok(data);
                })
                .orElseGet(() -> ApiResponse.error(40400, "business definition not found: " + businessId));
    }

    /**
     * 环节模型的能力目录（M7.2）：终端 Schema 投影 + 平台内置登记的并集。
     *
     * <p>回答 M7 验收标准的第一条——"目录项与设备能力一致，不存在能配不能跑"。目录里每个动作都带
     * 来源（{@code terminal} / {@code platform} / {@code external}），但来源<b>不进配置</b>（R3）：
     * 编辑器与校验看的是"能不能做"，不是"由谁做"。终端动作的值契约（{@code in}/{@code out}）为空——
     * 终端 Schema 只声明动作名清单、不含参数契约，这是"不知道"而非"没有"（见 {@link ActionContract}）。</p>
     *
     * <p>查询参数 {@code deviceId} 决定"投影哪台设备的能力"；不传则只返回平台内置动作
     * （{@code ai.stt} / {@code ai.tts}，任何设备都可用，不依赖设备 Schema）。</p>
     */
    @GetMapping("/actions/catalog")
    public ApiResponse<Map<String, Object>> actionCatalog(
            @RequestParam(required = false) String deviceId) {
        CapabilitySchemaV2 schema = deviceId == null ? null : capabilities.schemaOf(deviceId).orElse(null);
        List<ContractEntry> entries = actionCatalog.catalogFor(schema);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("deviceId", deviceId);
        data.put("schemaSynced", schema != null);
        data.put("count", entries.size());
        data.put("actions", entries.stream().map(entry -> contractEntryToMap(schema, entry)).toList());
        return ApiResponse.ok(data);
    }

    /** 单个动作的契约（含角色 / 版本 / 入参 / 产出 / 超时 / 错误 / 幂等，M7.1）。 */
    @GetMapping("/actions/catalog/{action}")
    public ApiResponse<Map<String, Object>> actionContract(
            @PathVariable String action,
            @RequestParam(required = false) String deviceId) {
        CapabilitySchemaV2 schema = deviceId == null ? null : capabilities.schemaOf(deviceId).orElse(null);
        return actionCatalog.entryOf(schema, action)
                .map(entry -> ApiResponse.ok(contractEntryToMap(schema, entry)))
                .orElseGet(() -> ApiResponse.error(40400, "动作未登记: " + action));
    }

    /**
     * 平台内置 provider 的装配概览（M7.4）：每个平台动作由哪个实现承担、当前是否可用。
     *
     * <p>这是"同一模型不改即可切换 provider"的**外部可观测面**。切换 provider（例如把本地
     * {@code say}+ffmpeg 换成云 TTS）后，这里应如实反映新的实现类名——目录与校验逻辑一行不改。</p>
     */
    @GetMapping("/actions/providers")
    public ApiResponse<Map<String, Object>> providers() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("providers", providers.overview());
        return ApiResponse.ok(data);
    }

    private Map<String, Object> contractEntryToMap(CapabilitySchemaV2 schema, ContractEntry entry) {
        ActionContract contract = entry.contract();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("action", contract.action());
        map.put("role", contract.role());
        map.put("version", contract.version());
        map.put("source", entry.source().id());
        map.put("in", contract.in().entrySet().stream()
                .collect(java.util.stream.Collectors.toMap(
                        Map.Entry::getKey, e -> e.getValue().id(), (a, b) -> a, LinkedHashMap::new)));
        map.put("out", contract.out().entrySet().stream()
                .collect(java.util.stream.Collectors.toMap(
                        Map.Entry::getKey, e -> e.getValue().id(), (a, b) -> a, LinkedHashMap::new)));
        map.put("timeoutMs", contract.timeoutMs());
        map.put("errors", contract.errors());
        map.put("idempotent", contract.idempotent());
        map.putAll(actionCatalog.documentation(schema, entry));
        return map;
    }

    private static Map<String, Object> definitionSummary(BusinessDefinitionStore.Stored stored) {        Map<String, Object> data = new LinkedHashMap<>();
        data.put("businessId", stored.definition().id());
        data.put("name", stored.definition().name());
        data.put("version", stored.version());
        data.put("uis", stored.definition().uis().size());
        data.put("flows", stored.definition().flows().stream().map(Flow::key).toList());
        data.put("mirror", stored.definition().mirror());
        return data;
    }

    // ── 内部 ──

    private static String asText(Object raw) {
        if (raw == null) {
            return null;
        }
        String text = String.valueOf(raw).trim();
        return text.isEmpty() ? null : text;
    }

    private Map<String, Object> sessionToMap(DebugSessionHandle s) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("sessionId", s.sessionId());
        data.put("deviceId", s.deviceId());
        data.put("type", s.type());
        data.put("status", s.status());
        data.put("startedAt", s.startedAt());
        data.put("startedAtIso", Instant.ofEpochMilli(s.startedAt()).toString());
        data.put("elapsedMs", System.currentTimeMillis() - s.startedAt());
        data.putAll(s.metrics());
        return data;
    }
}
