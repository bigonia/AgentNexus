package com.zwbd.agentnexus.sdui.v2.transport.sink;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityHash;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.capability.SchemaKind;
import com.zwbd.agentnexus.sdui.v2.capability.SchemaStreamAssembler;
import com.zwbd.agentnexus.sdui.v2.capability.TerminalSchema;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolException;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.transport.V2Contexts;
import com.zwbd.agentnexus.sdui.v2.transport.V2SessionBootstrapService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 初始化与 Schema 协商事件接收器。
 *
 * <p>一个接收器承担四个事件，因为它们共享同一份协商状态，拆开会让"校验失败要退回哪一步"
 * 变得分散：</p>
 *
 * <pre>
 * device.hello          开始/重启协商
 * device.schema.begin   登记一条待接收的 Schema 流
 * device.schema.end     收尾校验，通过则绑定并推进协商
 * device.ready          业务可用边界
 * </pre>
 *
 * <p>任何一项校验失败都置协商为 FAILED，且不写入缓存（指南 §3.2）。</p>
 */
@Slf4j
@Component
public class SchemaNegotiationEventSink implements V2Contexts.EventSink {

    private final CapabilityRegistryV2 capabilities;
    private final SchemaStreamAssembler assembler;
    private final V2SessionBootstrapService bootstrap;

    public SchemaNegotiationEventSink(CapabilityRegistryV2 capabilities,
                                      SchemaStreamAssembler assembler,
                                      V2SessionBootstrapService bootstrap) {
        this.capabilities = capabilities;
        this.assembler = assembler;
        this.bootstrap = bootstrap;
    }

    @Override
    public List<String> names() {
        return List.of(V2Names.DEVICE_HELLO, V2Names.DEVICE_SCHEMA_BEGIN,
                V2Names.DEVICE_SCHEMA_END, V2Names.DEVICE_READY);
    }

    @Override
    public void onEvent(V2Contexts.EventContext context) {
        switch (context.name()) {
            case V2Names.DEVICE_HELLO -> onHello(context);
            case V2Names.DEVICE_SCHEMA_BEGIN -> onBegin(context);
            case V2Names.DEVICE_SCHEMA_END -> onEnd(context);
            case V2Names.DEVICE_READY -> {
                if ("lcd085.v3".equals(text(context.body(), "protocol_version"))) {
                    bootstrap.onDeviceReady(context.deviceId());
                } else {
                    capabilities.markFailed(context.deviceId(), "device.ready 协议版本不是 lcd085.v3");
                }
            }
            default -> log.debug("忽略未知协商事件: {}", context.name());
        }
    }

    private void onHello(V2Contexts.EventContext context) {
        String deviceId = context.deviceId();
        JsonNode body = context.body();
        String protocolVersion = text(body, "protocol_version");
        if (!"lcd085.v3".equals(protocolVersion)) {
            capabilities.markFailed(deviceId, "device.hello 协议版本不是 lcd085.v3");
            return;
        }
        String commandHash = text(body, "command_schema_hash");
        String uiHash = text(body, "ui_schema_hash");
        if (commandHash == null || uiHash == null) {
            capabilities.markFailed(deviceId, "device.hello 缺少 command_schema_hash 或 ui_schema_hash");
            return;
        }
        if (!CapabilityHash.isWellFormed(commandHash) || !CapabilityHash.isWellFormed(uiHash)) {
            capabilities.markFailed(deviceId, "device.hello 的 hash 不是 64 位小写十六进制");
            return;
        }
        bootstrap.onHello(deviceId, protocolVersion, commandHash, uiHash);
    }

    private void onBegin(V2Contexts.EventContext context) {
        JsonNode body = context.body();
        SchemaKind kind = kindOf(text(body, "kind"));
        if (kind == null) {
            capabilities.markFailed(context.deviceId(), "device.schema.begin 的 kind 非法");
            return;
        }
        try {
            assembler.begin(context.deviceId(), kind,
                    text(body, "hash"),
                    intOf(body, "length", -1),
                    intOf(body, "chunks", -1));
        } catch (ProtocolException e) {
            capabilities.markFailed(context.deviceId(), "schema.begin 不合法: " + e.getMessage());
        }
    }

    private void onEnd(V2Contexts.EventContext context) {
        JsonNode body = context.body();
        SchemaKind kind = kindOf(text(body, "kind"));
        if (kind == null) {
            capabilities.markFailed(context.deviceId(), "device.schema.end 的 kind 非法");
            return;
        }
        TerminalSchema schema;
        try {
            schema = assembler.finish(context.deviceId(), kind, text(body, "hash"));
        } catch (ProtocolException e) {
            // 任一校验项失败：不确认 ready、不缓存内容
            capabilities.markFailed(context.deviceId(), "schema 校验失败: " + e.getMessage());
            return;
        }
        capabilities.bind(context.deviceId(), schema);
        bootstrap.onSchemaReceived(context.deviceId(), kind);
    }

    private static SchemaKind kindOf(String wire) {
        return SchemaKind.fromWire(wire).orElse(null);
    }

    private static String text(JsonNode body, String... names) {
        if (body == null) {
            return null;
        }
        for (String name : names) {
            JsonNode value = body.get(name);
            if (value != null && value.isTextual() && !value.asText().isBlank()) {
                return value.asText().trim();
            }
        }
        return null;
    }

    private static int intOf(JsonNode body, String name, int fallback) {
        if (body == null) {
            return fallback;
        }
        JsonNode value = body.get(name);
        return value != null && value.canConvertToInt() ? value.asInt() : fallback;
    }
}
