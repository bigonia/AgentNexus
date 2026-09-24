package com.zwbd.agentnexus.sdui.v2.session;

/**
 * 连接建立时的轻量握手信息。
 *
 * <p>设备标识来自 WebSocket URL query 的 {@code deviceId}（终端接入指南 §1）。
 * 协议版本与两份 Schema hash 不在 query 里，而是由连接建立后终端主动发送的
 * {@code device.hello} 事件携带，见 {@code CapabilityRegistryV2#onHello}。本记录因此
 * 允许两者为空：连接刚建立时只有设备标识是已知的。</p>
 */
public record DeviceHandshake(String deviceId, String protocolVersion,
                              String commandSchemaHash, String uiSchemaHash) {

    public static DeviceHandshake of(String deviceId, String protocolVersion,
                                     String commandSchemaHash, String uiSchemaHash) {
        return new DeviceHandshake(deviceId, protocolVersion, commandSchemaHash, uiSchemaHash);
    }

    /** 仅设备标识的连接初始握手。 */
    public static DeviceHandshake pending(String deviceId) {
        return new DeviceHandshake(deviceId, null, null, null);
    }

    /** 用 {@code device.hello} 补齐协议版本与两份 hash。 */
    public DeviceHandshake merge(DeviceHandshake incoming) {
        if (incoming == null) {
            return this;
        }
        return new DeviceHandshake(
                incoming.deviceId() != null ? incoming.deviceId() : deviceId,
                incoming.protocolVersion() != null ? incoming.protocolVersion() : protocolVersion,
                incoming.commandSchemaHash() != null ? incoming.commandSchemaHash() : commandSchemaHash,
                incoming.uiSchemaHash() != null ? incoming.uiSchemaHash() : uiSchemaHash);
    }

    /** 两份 hash 是否都已声明。 */
    public boolean hasSchemaHashes() {
        return commandSchemaHash != null && uiSchemaHash != null;
    }
}
