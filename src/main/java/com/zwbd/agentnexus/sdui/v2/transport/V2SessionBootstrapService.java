package com.zwbd.agentnexus.sdui.v2.transport;

import com.zwbd.agentnexus.sdui.orchestration.contract.DeviceDeploymentRecovery;
import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.capability.TerminalSchema;
import com.zwbd.agentnexus.sdui.v2.capability.TerminalSchemaVersions;
import com.zwbd.agentnexus.sdui.v2.capability.SchemaKind;
import com.zwbd.agentnexus.sdui.v2.capability.SchemaStreamAssembler;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolException;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent;
import com.zwbd.agentnexus.sdui.v2.session.DevicePresenceService;
import com.zwbd.agentnexus.sdui.v2.session.DeviceRuntimeReadyEvent;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.v2.system.SystemCommandService;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.v2.display.V2SystemViews;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Optional;

/**
 * 设备初始化与 Schema 协商的编排。
 *
 * <p>顺序固定为终端接入指南 §3 的流程，平台不得跳步：</p>
 *
 * <pre>
 * 连接建立（query deviceId）
 *   → 等 device.hello{protocol_version, command_schema_hash, ui_schema_hash}
 *   → 两份 Schema 逐一比对缓存；未命中就按窗口拉取：
 *       device.schema.get{kind, from, count} → begin（仅首窗）+ 0x31 分片 + 请求结果
 *       这一窗齐了就再要下一窗，直到收满 begin 声明的 chunks
 *   → 两份齐了发 device.schemas.ready{command_hash, ui_hash}
 *   → 等终端 device.ready
 *   → **此时才**恢复业务配置与系统期望值
 * </pre>
 *
 * <p>窗口拉取是必需的：整份 Schema 一次推完会把内存紧张的终端的发送队列撑满，
 * 表现为握手时 TLS 写分配失败、连接被掐断。</p>
 *
 * <p>关键差异（相对旧实现）：协商由 {@code device.hello} 驱动，而不是连接接管事件驱动；
 * 平台不再发 {@code capability.get}，也不再要求终端上传"整份 Schema 的单帧"。</p>
 */
@Slf4j
@Service
public class V2SessionBootstrapService {

    private final CapabilityRegistryV2 capabilities;
    private final SchemaStreamAssembler assembler;
    private final DeviceDeploymentRecovery deploymentRecovery;
    private final SystemCommandService systemCommandService;
    private final PlatformRequestService requests;
    private final DevicePresenceService presence;
    private final DeviceTaskExecutor deviceTasks;
    private final DeviceTenantScope tenantScope;
    private final PrimaryViewPublisher primaryViews;
    private final ApplicationEventPublisher eventPublisher;
    private final V2ProtocolProperties properties;

    @Autowired
    public V2SessionBootstrapService(CapabilityRegistryV2 capabilities,
                                     SchemaStreamAssembler assembler,
                                     DeviceDeploymentRecovery deploymentRecovery,
                                     SystemCommandService systemCommandService,
                                     PlatformRequestService requests,
                                     DevicePresenceService presence,
                                     DeviceTaskExecutor deviceTasks,
                                     DeviceTenantScope tenantScope,
                                     PrimaryViewPublisher primaryViews,
                                     V2ProtocolProperties properties,
                                     ApplicationEventPublisher eventPublisher) {
        this.capabilities = capabilities;
        this.assembler = assembler;
        this.deploymentRecovery = deploymentRecovery;
        this.systemCommandService = systemCommandService;
        this.requests = requests;
        this.presence = presence;
        this.deviceTasks = deviceTasks;
        this.tenantScope = tenantScope;
        this.primaryViews = primaryViews;
        this.properties = properties;
        this.eventPublisher = eventPublisher;
    }

    public V2SessionBootstrapService(CapabilityRegistryV2 capabilities,
                                     SchemaStreamAssembler assembler,
                                     DeviceDeploymentRecovery deploymentRecovery,
                                     SystemCommandService systemCommandService,
                                     PlatformRequestService requests,
                                     DevicePresenceService presence,
                                     DeviceTaskExecutor deviceTasks,
                                     DeviceTenantScope tenantScope,
                                     PrimaryViewPublisher primaryViews) {
        this(capabilities, assembler, deploymentRecovery, systemCommandService, requests, presence,
                deviceTasks, tenantScope, primaryViews, new V2ProtocolProperties(), null);
    }

    /**
     * 连接被接管：清掉上一代的协商上下文。
     *
     * <p>新连接必须重新执行完整 Schema/ready 流程，即使 hash 未变化（指南 §4）。业务恢复
     * 不在这里做——那时终端还没 ready，下发会拿到 {@code not_ready}。</p>
     */
    @EventListener
    public void onConnectionTakenOver(DeviceConnectionTakenOverEvent event) {
        assembler.clear(event.deviceId());
        capabilities.forgetDevice(event.deviceId());
        log.debug("连接接管，协商上下文已重置: device={}, generation={}",
                event.deviceId(), event.currentGeneration());
    }

    /** 收到 {@code device.hello}：开始（或重启）协商。 */
    public void onHello(String deviceId, String protocolVersion, String commandHash, String uiHash) {
        capabilities.onHello(deviceId, protocolVersion, commandHash, uiHash);
        proceed(deviceId);
    }

    /** 某一 kind 的分片流已组装并校验通过。 */
    public void onSchemaReceived(String deviceId, SchemaKind kind) {
        log.debug("Schema 已就位: device={}, kind={}", deviceId, kind);
        proceed(deviceId);
    }

    /**
     * 终端主动上报 {@code device.ready}：业务可用边界。
     *
     * <p>只有到这里才能恢复业务配置与系统期望值；早于它下发会得到 {@code not_ready}。</p>
     */
    public void onDeviceReady(String deviceId) {
        if (!capabilities.markReady(deviceId)) {
            if (capabilities.businessAllowed(deviceId)) {
                log.debug("忽略重复的 device.ready: device={}", deviceId);
                return;
            }
            log.warn("device.ready 未能生效，跳过业务恢复: device={}", deviceId);
            return;
        }
        boolean accepted = deviceTasks.execute(deviceId, "device.ready",
                () -> tenantScope.runWith(deviceId, () -> initializeAfterReady(deviceId)));
        if (!accepted) {
            capabilities.markFailed(deviceId, "device.ready 初始化任务队列已满");
            log.warn("device.ready 初始化未排队，设备保持不可用: device={}", deviceId);
        }
    }

    /** Any work that can await a terminal response must stay off the WebSocket reader thread. */
    private void initializeAfterReady(String deviceId) {
        if (sceneRegistry != null) {
            sceneRegistry.switching(deviceId, () -> { initializeAfterReadyAdmitted(deviceId); return null; });
        } else initializeAfterReadyAdmitted(deviceId);
    }

    private com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry sceneRegistry;

    @org.springframework.beans.factory.annotation.Autowired
    public void setSceneRegistry(com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry registry) { this.sceneRegistry = registry; }

    private void initializeAfterReadyAdmitted(String deviceId) {
        if (presence.showClaimCodeIfUnclaimed(deviceId)) {
            log.info("未认领设备初始化完成，已展示认领码: device={}", deviceId);
            return;
        }
        boolean deploymentsRecovered = deploymentRecovery.recover(deviceId);
        if (!deploymentsRecovered) {
            primaryViews.publishSection(deviceId, V2SystemViews.deviceDefault(), null);
        }
        systemCommandService.resendDesired(deviceId);
        if (eventPublisher != null) {
            try {
                eventPublisher.publishEvent(new DeviceRuntimeReadyEvent(deviceId, deploymentsRecovered));
            } catch (RuntimeException failure) {
                log.error("设备 ready 后的运行时续接恢复异常，不影响设备初始化: device={}", deviceId, failure);
            }
        }
        log.info("设备初始化完成，业务已恢复: device={}", deviceId);
    }

    /**
     * 协商推进会走到下一个未满足的前置条件。
     *
     * <p>每一步只做一件事：缺 Schema 就请求缺的那一份；两份齐了就下发
     * {@code device.schemas.ready}；已 ready 则不再动作（幂等，重复的 hello 或重复的
     * schema.end 不会产生第二次 ready 下发）。</p>
     */
    private void proceed(String deviceId) {
        while (true) {
            SchemaKind missing = capabilities.missingKind(deviceId).orElse(null);
            if (missing == null) {
                break;
            }
            if (capabilities.bindFromCache(deviceId, missing)) {
                continue;
            }
            requestSchema(deviceId, missing);
            return;
        }

        CapabilityRegistryV2.Readiness readiness = capabilities.readinessOf(deviceId);
        if (readiness == CapabilityRegistryV2.Readiness.SCHEMA_PENDING) {
            sendSchemasReady(deviceId);
        } else if (readiness == CapabilityRegistryV2.Readiness.READY) {
            log.debug("协商已完成，忽略重复推进请求: device={}", deviceId);
        } else {
            log.debug("协商无需推进: device={}, readiness={}", deviceId, readiness);
        }
    }

    /**
     * 请求第一窗分片。
     *
     * <p>整份 Schema 一次性推给平台会逼终端把自己的发送队列撑满（内存紧的设备直接死在
     * TLS 写加密上），因此改为平台按窗拉取：一次只让终端发 {@code count} 片，
     * 收完这一窗再要下一窗。</p>
     */
    private void requestSchema(String deviceId, SchemaKind kind) {
        requestSchemaWindow(deviceId, kind, 0);
    }

    private void requestSchemaWindow(String deviceId, SchemaKind kind, int from) {
        int count = Math.max(1, properties.getSchemaWindowChunks());
        log.info("请求 Schema 分片窗口: device={}, kind={}, from={}, count={}", deviceId, kind, from, count);
        requests.send(deviceId, V2Names.DEVICE_SCHEMA_GET,
                        Map.of("kind", kind.wireName(), "from", from, "count", count))
                .thenAccept(outcome -> {
                    if (!outcome.ok()) {
                        log.warn("Schema 分片窗口未获终端确认: device={}, kind={}, from={}, error={}",
                                deviceId, kind, from, outcome.error());
                        capabilities.markFailed(deviceId,
                                "device.schema.get(" + kind.wireName() + ") 失败: " + outcome.error());
                        return;
                    }
                    // 校验与绑定要落库，不能压在连接读线程上
                    boolean accepted = deviceTasks.execute(deviceId, "device.schema.window",
                            () -> tenantScope.runWith(deviceId, () -> advanceSchemaWindow(deviceId, kind, from, count)));
                    if (!accepted) {
                        capabilities.markFailed(deviceId, "Schema 窗口推进任务队列已满");
                    }
                });
    }

    /** 一窗收完后的判定：没齐就再要一窗，齐了就校验、绑定并推进协商。 */
    private void advanceSchemaWindow(String deviceId, SchemaKind kind, int from, int count) {
        Optional<SchemaStreamAssembler.Progress> progress = assembler.progress(deviceId, kind);
        if (progress.isEmpty()) {
            capabilities.markFailed(deviceId, "缺少 Schema 流声明: " + kind.wireName());
            return;
        }
        int received = progress.get().received();
        int total = progress.get().total();
        int expected = Math.min(count, total - from);
        if (received - from != expected) {
            // 终端没有按窗发送：丢弃半截内容，整份重来（不做部分信任）
            assembler.clear(deviceId);
            capabilities.markFailed(deviceId, "Schema 窗口分片数不符: 期望 " + expected + "，实收 " + (received - from));
            return;
        }
        if (received < total) {
            requestSchemaWindow(deviceId, kind, received);
            return;
        }
        TerminalSchema schema;
        try {
            schema = assembler.finish(deviceId, kind);
        } catch (ProtocolException failure) {
            // 任一校验项失败：不确认 ready、不缓存内容
            capabilities.markFailed(deviceId, "schema 校验失败: " + failure.getMessage());
            return;
        }
        capabilities.bind(deviceId, schema);
        onSchemaReceived(deviceId, kind);
    }

    private void sendSchemasReady(String deviceId) {
        String commandHash = capabilities.declaredHashOf(deviceId, SchemaKind.COMMAND).orElse(null);
        String uiHash = capabilities.declaredHashOf(deviceId, SchemaKind.UI).orElse(null);
        if (commandHash == null || uiHash == null) {
            capabilities.markFailed(deviceId, "缺少声明 hash，无法下发 device.schemas.ready");
            return;
        }
        var command = capabilities.rawSchemaFor(deviceId, com.zwbd.agentnexus.sdui.v2.capability.SchemaKind.COMMAND);
        var ui = capabilities.rawSchemaFor(deviceId, com.zwbd.agentnexus.sdui.v2.capability.SchemaKind.UI);
        int commandVersion = command.map(s -> s.json().path("command_schema_version").asInt(-1)).orElse(-1);
        int uiVersion = ui.map(s -> s.json().path("ui_schema_version").asInt(-1)).orElse(-1);
        if (commandVersion != TerminalSchemaVersions.COMMAND || uiVersion != TerminalSchemaVersions.UI) {
            capabilities.markFailed(deviceId, "Schema 版本不匹配：平台支持 Command Schema "
                    + TerminalSchemaVersions.COMMAND + " / UI Schema " + TerminalSchemaVersions.UI
                    + "，终端上报 " + commandVersion + " / " + uiVersion);
            return;
        }
        // 先置为 READY_SENT：终端回 device.ready 之前不开放业务
        capabilities.markReadySent(deviceId);
        log.info("下发 device.schemas.ready: device={}, commandHash={}, uiHash={}",
                deviceId, commandHash.substring(0, 16), uiHash.substring(0, 16));
        requests.send(deviceId, V2Names.DEVICE_SCHEMAS_READY,
                        Map.of("command_hash", commandHash, "ui_hash", uiHash))
                .thenAccept(outcome -> {
                    if (!outcome.ok()) {
                        log.warn("device.schemas.ready 未获终端确认: device={}, error={}",
                                deviceId, outcome.error());
                        capabilities.markFailed(deviceId, "device.schemas.ready 失败: " + outcome.error());
                    }
                });
    }
}
