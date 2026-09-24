package com.zwbd.agentnexus.sdui.v2.transport;

import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.capability.SchemaKind;
import com.zwbd.agentnexus.sdui.v2.capability.SchemaStreamAssembler;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent;
import com.zwbd.agentnexus.sdui.v2.system.SystemCommandService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * 设备初始化与 Schema 协商的编排。
 *
 * <p>顺序固定为终端接入指南 §3 的流程，平台不得跳步：</p>
 *
 * <pre>
 * 连接建立（query deviceId）
 *   → 等 device.hello{protocol_version, command_schema_hash, ui_schema_hash}
 *   → 两份 Schema 逐一比对缓存；未命中就 device.schema.get{kind}
 *   → 收 device.schema.begin + 0x31 分片 + device.schema.end，逐项校验
 *   → 两份齐了发 device.schemas.ready{command_hash, ui_hash}
 *   → 等终端 device.ready
 *   → **此时才**恢复业务配置与系统期望值
 * </pre>
 *
 * <p>关键差异（相对旧实现）：协商由 {@code device.hello} 驱动，而不是连接接管事件驱动；
 * 平台不再发 {@code capability.get}，也不再要求终端上传"整份 Schema 的单帧"。</p>
 */
@Slf4j
@Service
public class V2SessionBootstrapService {

    private final CapabilityRegistryV2 capabilities;
    private final SchemaStreamAssembler assembler;
    private final BusinessConfigService businessConfigService;
    private final SystemCommandService systemCommandService;
    private final PlatformRequestService requests;

    public V2SessionBootstrapService(CapabilityRegistryV2 capabilities,
                                     SchemaStreamAssembler assembler,
                                     BusinessConfigService businessConfigService,
                                     SystemCommandService systemCommandService,
                                     PlatformRequestService requests) {
        this.capabilities = capabilities;
        this.assembler = assembler;
        this.businessConfigService = businessConfigService;
        this.systemCommandService = systemCommandService;
        this.requests = requests;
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
        capabilities.markReady(deviceId);
        if (!capabilities.businessAllowed(deviceId)) {
            log.warn("device.ready 未能生效，跳过业务恢复: device={}", deviceId);
            return;
        }
        businessConfigService.resendIfActive(deviceId);
        systemCommandService.resendDesired(deviceId);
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

    private void requestSchema(String deviceId, SchemaKind kind) {
        log.info("请求缺失的 Schema: device={}, kind={}", deviceId, kind);
        requests.send(deviceId, V2Names.DEVICE_SCHEMA_GET, Map.of("kind", kind.wireName()))
                .thenAccept(outcome -> {
                    if (!outcome.ok()) {
                        capabilities.markFailed(deviceId,
                                "device.schema.get(" + kind.wireName() + ") 失败: " + outcome.error());
                    }
                });
    }

    private void sendSchemasReady(String deviceId) {
        String commandHash = capabilities.declaredHashOf(deviceId, SchemaKind.COMMAND).orElse(null);
        String uiHash = capabilities.declaredHashOf(deviceId, SchemaKind.UI).orElse(null);
        if (commandHash == null || uiHash == null) {
            capabilities.markFailed(deviceId, "缺少声明 hash，无法下发 device.schemas.ready");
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
                        capabilities.markFailed(deviceId, "device.schemas.ready 失败: " + outcome.error());
                    }
                });
    }
}
