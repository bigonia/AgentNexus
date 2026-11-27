package com.zwbd.agentnexus.sdui.v2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityHash;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.capability.SchemaKind;
import com.zwbd.agentnexus.sdui.v2.capability.TerminalSchema;
import com.zwbd.agentnexus.sdui.v2.session.DeviceHandshake;
import com.zwbd.agentnexus.sdui.v2.sim.SimulatedLcd085Device;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * v2 单元测试的公共构造辅助。
 */
public final class V2TestSupport {

    private V2TestSupport() {}

    public static ObjectMapper objectMapper() {
        return new ObjectMapper();
    }

    public static V2ProtocolProperties properties() {
        return new V2ProtocolProperties();
    }

    /**
     * 构造一个处于打开状态的模拟 WebSocket 会话。
     *
     * <p>关键：{@code close()} 必须真的把会话翻成关闭态。真实会话关闭后 {@code isOpen()} 立即变 false，
     * 平台侧的在线判定（{@code DeviceConnectionRegistry.isOnline}）正是读它；若桩把 {@code isOpen()}
     * 固定为 true，则"平台主动断开后设备变离线"这类用例会失败，而这种失败看起来像生产代码的 bug。</p>
     */
    public static WebSocketSession openSession(String sessionId) {
        WebSocketSession session = mock(WebSocketSession.class);
        AtomicBoolean open = new AtomicBoolean(true);
        when(session.getId()).thenReturn(sessionId);
        when(session.isOpen()).thenAnswer(invocation -> open.get());
        try {
            doAnswer(invocation -> {
                open.set(false);
                return null;
            }).when(session).close(any(CloseStatus.class));
        } catch (IOException e) {
            throw new IllegalStateException("构造模拟 WebSocket 会话失败", e);
        }
        return session;
    }

    /**
     * 一份"两份 Schema hash 相同"的握手信息。
     *
     * <p>v2 的 {@code device.hello} 携带**两份** hash（command / ui）。绝大多数用例只关心"知不知道
     * hash"，不关心两份是否不同，因此默认同值；需要区分两片 Schema 的用例用三参数重载。</p>
     */
    public static DeviceHandshake handshake(String deviceId, String hash) {
        return handshake(deviceId, hash, hash);
    }

    public static DeviceHandshake handshake(String deviceId, String commandHash, String uiHash) {
        return new DeviceHandshake(deviceId, "lcd085.v3", commandHash, uiHash);
    }

    // ── 能力协商 ────────────────────────────────────────────────────────────

    /**
     * 把模拟固件的两份 Schema 走完整协商并置为 {@code READY}。
     *
     * <p>刻意走真实的 {@code onHello → bind → markReady} 而不是直接塞缓存：这三步的顺序本身就是
     * 闸门语义（hello 定 hash、bind 做 hash 校验、ready 才放行业务）。用后门把设备设成 ready 的测试
     * 会漏掉"hash 不匹配"和"ready 早于 schema"这两类真实故障。</p>
     */
    public static void bootstrapCapability(CapabilityRegistryV2 registry, String deviceId) {
        registry.onHello(deviceId, "lcd085.v3",
                SimulatedLcd085Device.COMMAND_SCHEMA_HASH, SimulatedLcd085Device.UI_SCHEMA_HASH);
        registry.bind(deviceId, terminalSchema(SchemaKind.COMMAND, SimulatedLcd085Device.COMMAND_SCHEMA_JSON));
        registry.bind(deviceId, terminalSchema(SchemaKind.UI, SimulatedLcd085Device.UI_SCHEMA_JSON));
        registry.markReady(deviceId);
    }

    /** 由原始 JSON 字节构造一份终端 Schema，hash 按终端定义的方式计算。 */
    public static TerminalSchema terminalSchema(SchemaKind kind, String json) {
        byte[] raw = json.getBytes(StandardCharsets.UTF_8);
        try {
            return new TerminalSchema(kind, CapabilityHash.sha256Hex(raw),
                    raw, objectMapper().readTree(raw));
        } catch (IOException e) {
            throw new IllegalStateException("测试 Schema 不是合法 JSON", e);
        }
    }
}
