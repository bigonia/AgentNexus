package com.zwbd.agentnexus.sdui.v2.transport;

import com.zwbd.agentnexus.sdui.v2.session.DeviceConnection;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.session.DeviceHandshake;
import com.zwbd.agentnexus.sdui.v2.session.DevicePresenceService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * v2 WebSocket 接入端点（{@code /ws/sdui/v2}）。
 *
 * <p>设备标识只在连接建立时从 URL query 的 {@code deviceId} 确定一次（指南 §1）。
 * 连接建立后平台**不做任何主动下发**——包括能力请求：终端会先发 {@code device.hello}，
 * 协商由 {@code V2SessionBootstrapService} 按"先确认能力、再恢复业务"的顺序推进。</p>
 *
 * <p>上行消息做连接代次校验，旧连接的迟到消息被明确忽略（指南 §1「新连接应替换旧连接」）。</p>
 */
@Slf4j
@Component
public class SduiV2WebSocketHandler extends TextWebSocketHandler {

    private static final String[] DEVICE_ID_PARAMS = {"deviceId", "deviceid", "device_id"};

    private final DeviceConnectionRegistry connections;
    private final SduiV2MessageRouter router;
    private final DevicePresenceService presence;

    public SduiV2WebSocketHandler(DeviceConnectionRegistry connections,
                                  SduiV2MessageRouter router,
                                  DevicePresenceService presence) {
        this.connections = connections;
        this.router = router;
        this.presence = presence;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        String deviceId = firstNonNull(queryParams(session), DEVICE_ID_PARAMS);
        if (deviceId == null) {
            // 没有设备标识就无法归属消息与租户；不猜、不建立隐式身份，等对端重连
            log.warn("v2 连接缺少 deviceId 查询参数，已拒绝绑定: session={}", session.getId());
            return;
        }
        connections.attach(deviceId, session, DeviceHandshake.pending(deviceId));
        // 建档与在场标记：v2 没有心跳，连接建立就是首次接触。放在 attach 之后、等 hello 之前——
        // 设备行存在是管理面可见性与后续部署归属的前提，不该等到协商成功才做（协商失败的设备
        // 同样"来过"，运维需要看到它）。
        presence.markConnected(deviceId, session.getId(), remoteAddress(session));
        log.info("v2 设备连接已建立，等待 device.hello: device={}, session={}", deviceId, session.getId());
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        long receivedUtcMs=System.currentTimeMillis(), receivedNanos=System.nanoTime();
        String deviceId = connections.deviceIdOfSession(session.getId());
        if (deviceId == null) {
            log.debug("未绑定设备的连接发送文本帧，已忽略: session={}", session.getId());
            return;
        }
        Long generation = currentGeneration(deviceId, session);
        if (generation == null) {
            return;
        }
        router.onText(deviceId, generation, message.getPayload(), receivedUtcMs, receivedNanos);
    }

    @Override
    protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) {
        String deviceId = connections.deviceIdOfSession(session.getId());
        if (deviceId == null) {
            log.debug("未绑定设备的连接发送二进制帧，已忽略: session={}", session.getId());
            return;
        }
        Long generation = currentGeneration(deviceId, session);
        if (generation == null) {
            return;
        }
        byte[] frame = new byte[message.getPayload().remaining()];
        message.getPayload().get(frame);
        router.onBinary(deviceId, generation, frame);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        String deviceId = connections.deviceIdOfSession(session.getId());
        // 先读 deviceId 再 detach：detach 会清掉 session → deviceId 的映射
        connections.detach(session);
        // 网络断开不触发业务 reset，也不清理终端业务状态；平台侧等待重连或由接管兜底（指南 §4）
        log.info("v2 连接已关闭: device={}, session={}, status={}", deviceId, session.getId(), status.getCode());
        // 在场记录要回落，否则管理面会一直显示"在线"。序号在 registry 里已经判过一次接管，
        // 这里再按 sessionId 判一次是为了防止"新连接已接管、旧连接的 close 才姗姗来迟"这种顺序。
        String reason = status.getReason();
        if (reason == null || reason.isBlank()) {
            reason = "websocket_close_" + status.getCode();
        }
        presence.markDisconnected(deviceId, session.getId(), reason);
    }

    // ── 内部 ────────────────────────────────────────────────────────────────

    /**
     * 代次校验。连接已被新连接接管时返回 null，消息被忽略。
     */
    private Long currentGeneration(String deviceId, WebSocketSession session) {
        Optional<DeviceConnection> current = connections.find(deviceId);
        if (current.isEmpty() || !session.getId().equals(current.get().sessionId())) {
            log.debug("忽略已被接管连接的迟到消息: device={}, session={}", deviceId, session.getId());
            return null;
        }
        long generation = current.get().getGeneration();
        if (!connections.isCurrent(deviceId, generation)) {
            return null;
        }
        return generation;
    }

    private static Map<String, List<String>> queryParams(WebSocketSession session) {
        if (session.getUri() == null) {
            return Map.of();
        }
        try {
            return UriComponentsBuilder.fromUri(session.getUri()).build().getQueryParams();
        } catch (RuntimeException e) {
            log.debug("解析连接参数失败: {}", e.getMessage());
            return Map.of();
        }
    }

    private static String remoteAddress(WebSocketSession session) {
        return session.getRemoteAddress() == null || session.getRemoteAddress().getAddress() == null
                ? null : session.getRemoteAddress().getAddress().getHostAddress();
    }

    private static String firstNonNull(Map<String, List<String>> params, String[] names) {
        for (String name : names) {
            List<String> values = params.get(name);
            if (values == null || values.isEmpty()) {
                continue;
            }
            String value = values.get(0);
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }
}
