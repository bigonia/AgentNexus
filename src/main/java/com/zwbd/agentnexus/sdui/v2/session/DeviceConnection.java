package com.zwbd.agentnexus.sdui.v2.session;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.time.Instant;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 一个设备的当前有效连接。
 *
 * <p>{@code generation} 是连接代次，每次新连接接管时自增。上行报文只有在
 * {@code generation} 与当前值一致时才被处理，用于实现 04_PROTOCOL_MODEL.md §2
 * "旧连接后续消息全部忽略"。</p>
 */
@Slf4j
@Getter
public class DeviceConnection {

    private final String deviceId;
    private final long generation;
    private final WebSocketSession session;
    private final Instant connectedAt;
    /** Fair outbound gate: synchronous control sends queued ahead of best-effort Canvas frames. */
    private final ReentrantLock outboundLock = new ReentrantLock(true);

    private DeviceHandshake handshake;

    public DeviceConnection(String deviceId, long generation, WebSocketSession session, DeviceHandshake handshake) {
        this.deviceId = deviceId;
        this.generation = generation;
        this.session = session;
        this.handshake = handshake;
        this.connectedAt = Instant.now();
    }

    public void updateHandshake(DeviceHandshake merged) {
        this.handshake = merged;
    }

    public String protocolVersion() {
        return handshake != null ? handshake.protocolVersion() : null;
    }

    public String commandSchemaHash() {
        return handshake != null ? handshake.commandSchemaHash() : null;
    }

    public String uiSchemaHash() {
        return handshake != null ? handshake.uiSchemaHash() : null;
    }

    public boolean isOpen() {
        return session != null && session.isOpen();
    }

    /** 关闭底层会话。平台侧强制断开的唯一手段。 */
    public void close() {
        if (session == null || !session.isOpen()) {
            return;
        }
        try {
            session.close(CloseStatus.NORMAL.withReason("disconnected by platform"));
        } catch (IOException e) {
            log.debug("关闭设备会话失败: device={}", deviceId, e);
        }
    }

    public String sessionId() {
        return session != null ? session.getId() : null;
    }

    public ReentrantLock outboundLock() {
        return outboundLock;
    }
}
