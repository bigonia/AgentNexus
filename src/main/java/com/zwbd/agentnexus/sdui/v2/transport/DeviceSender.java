package com.zwbd.agentnexus.sdui.v2.transport;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.protocol.BinaryDataType;
import com.zwbd.agentnexus.sdui.v2.protocol.BinaryFrameCodecV2;
import com.zwbd.agentnexus.sdui.v2.protocol.EnvelopeCodec;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolException;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnection;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent;
import com.zwbd.agentnexus.sdui.v2.session.DeviceDisconnectedEvent;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.context.event.EventListener;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.TimeUnit;

/**
 * v2 出站发送器。
 *
 * <p>04_PROTOCOL_MODEL.md §8 要求"单个 Binary chunk 必须有大小上限、控制消息优先于 Canvas 和遥测、
 * 所有发送与接收队列有固定上限"。本类实现这三条约束的具体形态。</p>
 *
 * <p>两类发送语义刻意分开：</p>
 * <ul>
 *   <li>{@link #sendControl}/{@link #sendBinary}：有界的同步发送。队列满时明确失败，不阻塞等待，
 *       也不无限缓存（02_SYSTEM_BOUNDARY.md §3「不允许通过无限缓存维持表面成功」）。</li>
 *   <li>{@link #sendCanvasFrame}：非阻塞的"只保留最新帧"发送。消费不足时丢弃旧帧，
 *       对应 03_UI_MODEL.md §4.3 与 04_PROTOCOL_MODEL.md §8。</li>
 * </ul>
 */
@Slf4j
@Component
public class DeviceSender {

    private final DeviceConnectionRegistry connections;
    private final EnvelopeCodec codec;
    private final V2ProtocolProperties properties;

    /** 每设备在途控制消息计数，用于实现有界队列。 */
    private final Map<String, AtomicInteger> inFlightControl = new ConcurrentHashMap<>();

    /** 每设备单一 Canvas drain 状态；重连时复用，避免旧 session 慢写与新 drain 并行。 */
    private final Map<String, CanvasSendState> canvasStates = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> droppedCanvasFrames = new ConcurrentHashMap<>();
    private final AtomicLong totalDroppedCanvasFrames = new AtomicLong();
    private final Map<String, BinaryDataType> canvasDataTypes = new ConcurrentHashMap<>();

    private final ScheduledExecutorService canvasExecutor = Executors.newScheduledThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "sdui-v2-canvas-sender");
        thread.setDaemon(true);
        return thread;
    });

    public DeviceSender(DeviceConnectionRegistry connections, EnvelopeCodec codec, V2ProtocolProperties properties) {
        this.connections = connections;
        this.codec = codec;
        this.properties = properties;
    }

    public boolean isCurrentGeneration(String deviceId, long generation) {
        return connections.isCurrent(deviceId, generation);
    }

    // ── 控制面 ──────────────────────────────────────────────────────────────

    /** 发送一个 JSON 控制报文（请求或结果）。队列满或设备离线时返回 false。 */
    public boolean sendControl(String deviceId, JsonNode envelope) {
        return sendText(deviceId, codec.toJson(envelope));
    }

    public boolean sendControl(String deviceId, JsonNode envelope, long expectedGeneration) {
        return sendText(deviceId, codec.toJson(envelope), expectedGeneration);
    }

    public boolean sendText(String deviceId, String json) {
        return sendText(deviceId, json, null);
    }

    private boolean sendText(String deviceId, String json, Long expectedGeneration) {
        int messageBytes = json == null ? 0 : json.getBytes(StandardCharsets.UTF_8).length;
        if (messageBytes > properties.getMaxMessageBytes()) {
            log.warn("Text 消息超过 WebSocket 上限，拒绝发送: device={}, bytes={}, limit={}",
                    deviceId, messageBytes, properties.getMaxMessageBytes());
            return false;
        }
        Optional<DeviceConnection> connection = connections.find(deviceId);
        if (connection.isEmpty() || !connection.get().isOpen()
                || (expectedGeneration != null && !connections.isCurrent(deviceId, expectedGeneration))) {
            log.debug("设备不在线，控制消息丢弃: device={}", deviceId);
            return false;
        }
        AtomicInteger inFlight = inFlightControl.computeIfAbsent(deviceId, key -> new AtomicInteger());
        int queued = inFlight.incrementAndGet();
        if (queued > properties.getMaxControlQueue()) {
            inFlight.decrementAndGet();
            log.warn("设备控制队列已满，拒绝发送: device={}, queued={}, limit={}",
                    deviceId, queued - 1, properties.getMaxControlQueue());
            return false;
        }
        DeviceConnection selected = connection.get();
        try {
            selected.outboundLock().lock();
            if (!isCurrentConnection(deviceId, selected)
                    || (expectedGeneration != null && !connections.isCurrent(deviceId, expectedGeneration))) {
                return false;
            }
            return writeText(selected, json);
        } finally {
            if (selected.outboundLock().isHeldByCurrentThread()) {
                selected.outboundLock().unlock();
            }
            inFlight.decrementAndGet();
            resumeCanvas(deviceId);
        }
    }

    // ── 数据面 ──────────────────────────────────────────────────────────────

    /** 发送一个二进制帧。超出单帧上限时抛出 {@code frame_too_large}。 */
    public boolean sendBinary(String deviceId, BinaryDataType dataType, byte[] payload) {
        byte[] frame = BinaryFrameCodecV2.encode(dataType, payload, properties.maxBinaryPayloadBytes());
        return sendBinaryFrame(deviceId, frame, null);
    }

    /** Sends only if the connection generation still matches the transfer authorization. */
    public boolean sendBinary(String deviceId, BinaryDataType dataType, byte[] payload, long expectedGeneration) {
        byte[] frame = BinaryFrameCodecV2.encode(dataType, payload, properties.maxBinaryPayloadBytes());
        return sendBinaryFrame(deviceId, frame, expectedGeneration);
    }

    private boolean sendBinaryFrame(String deviceId, byte[] frame, Long expectedGeneration) {
        Optional<DeviceConnection> connection = connections.find(deviceId);
        if (connection.isEmpty() || !connection.get().isOpen()
                || (expectedGeneration != null && !connections.isCurrent(deviceId, expectedGeneration))) {
            return false;
        }
        AtomicInteger inFlight = inFlightControl.computeIfAbsent(deviceId, key -> new AtomicInteger());
        int queued = inFlight.incrementAndGet();
        if (queued > properties.getMaxControlQueue()) {
            inFlight.decrementAndGet();
            log.warn("设备发送队列已满，二进制帧被丢弃: device={}, dataType 帧", deviceId);
            return false;
        }
        DeviceConnection selected = connection.get();
        try {
            selected.outboundLock().lock();
            if (!isCurrentConnection(deviceId, selected)
                    || (expectedGeneration != null && !connections.isCurrent(deviceId, expectedGeneration))) {
                return false;
            }
            return writeBinary(selected, frame);
        } finally {
            if (selected.outboundLock().isHeldByCurrentThread()) {
                selected.outboundLock().unlock();
            }
            inFlight.decrementAndGet();
            resumeCanvas(deviceId);
        }
    }

    /**
     * 非阻塞发送一帧 Canvas 数据。
     *
     * <p>实现 03_UI_MODEL.md §4.3「消费速度不足时不能无限排队，应优先保留最新帧」：
     * 待发槽位深度固定为 1，新帧覆盖尚未发出的旧帧并计数。</p>
     */
    public void sendCanvasFrame(String deviceId, byte[] frame) {
        sendCanvasFrame(deviceId, BinaryDataType.CANVAS, frame);
    }

    public boolean sendCanvasFrame(String deviceId, BinaryDataType type, byte[] frame) {
        return sendCanvasFrame(deviceId, type, frame, null);
    }

    /** 非阻塞发送最新 Canvas 帧，并可选限制成功发送帧率。 */
    public boolean sendCanvasFrame(String deviceId, BinaryDataType type, byte[] frame, Integer maxFps) {
        if (connections.find(deviceId).filter(DeviceConnection::isOpen).isEmpty()) {
            return false;
        }
        canvasDataTypes.put(deviceId, type);
        CanvasSendState state;
        boolean startDrain;
        while (true) {
            state = canvasStates.computeIfAbsent(deviceId, key -> new CanvasSendState());
            synchronized (state) {
                if (canvasStates.get(deviceId) != state) {
                    continue;
                }
                if (state.closing) {
                    return false;
                }
                if (state.submittedFrames == 0) {
                    state.summaryStartedAtNanos = System.nanoTime();
                }
                state.submittedFrames++;
                state.lastSubmittedAtNanos = System.nanoTime();
                if (!state.summaryScheduled) {
                    state.summaryScheduled = true;
                    CanvasSendState summaryState = state;
                    canvasExecutor.schedule(() -> summarizeCanvas(deviceId, summaryState), 5, TimeUnit.SECONDS);
                }
                state.maxFps = maxFps;
                byte[] replaced = state.pendingFrame.getAndSet(frame);
                if (replaced != null) recordDroppedCanvasFrame(deviceId);
                startDrain = state.draining.compareAndSet(false, true);
                break;
            }
        }
        if (startDrain) {
            CanvasSendState scheduledState = state;
            canvasExecutor.execute(() -> drainCanvas(deviceId, scheduledState));
        }
        return true;
    }

    private void drainCanvas(String deviceId, CanvasSendState state) {
        try {
            while (true) {
                DeviceConnection connection = connections.find(deviceId)
                        .filter(DeviceConnection::isOpen).orElse(null);
                byte[] frame;
                if (connection == null) {
                    synchronized (state) {
                        if (state.pendingFrame.getAndSet(null) != null) {
                            recordDroppedCanvasFrame(deviceId);
                        }
                        state.draining.set(false);
                        removeIdleCanvasState(deviceId, state);
                    }
                    return;
                }
                boolean locked;
                synchronized (state) {
                    if (state.pendingFrame.get() == null) {
                        state.draining.set(false);
                        removeIdleCanvasState(deviceId, state);
                        return;
                    }
                    long waitNanos = state.nextSendAtNanos - System.nanoTime();
                    if (waitNanos > 0) {
                        canvasExecutor.schedule(() -> drainCanvas(deviceId, state),
                                waitNanos, TimeUnit.NANOSECONDS);
                        return;
                    }
                    try {
                        locked = connection.outboundLock().tryLock(0, TimeUnit.NANOSECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        state.draining.set(false);
                        return;
                    }
                    if (!locked) {
                        // A control send is active or queued. Leave the latest frame in its slot;
                        // the control sender will kick the drain after releasing the fair lock.
                        state.draining.set(false);
                        return;
                    }
                    if (!isCurrentConnection(deviceId, connection)) {
                        connection.outboundLock().unlock();
                        continue;
                    }
                    frame = state.pendingFrame.getAndSet(null);
                }
                try {
                    byte[] encoded = BinaryFrameCodecV2.encode(
                            canvasDataTypes.getOrDefault(deviceId, BinaryDataType.CANVAS), frame,
                            properties.maxBinaryPayloadBytes());
                    long writeStarted = System.nanoTime();
                    if (writeBinary(connection, encoded)) {
                        synchronized (state) {
                            state.writtenFrames++;
                            state.writtenBytes += encoded.length;
                            state.writeNanos += System.nanoTime() - writeStarted;
                        }
                        Integer maxFps = state.maxFps;
                        state.nextSendAtNanos = maxFps == null ? 0L
                                : System.nanoTime() + TimeUnit.SECONDS.toNanos(1) / maxFps;
                    } else {
                        recordDroppedCanvasFrame(deviceId);
                    }
                } catch (ProtocolException e) {
                    recordDroppedCanvasFrame(deviceId);
                    log.warn("Canvas 帧发送被拒绝: device={}, error={}", deviceId, e.code());
                } finally {
                    connection.outboundLock().unlock();
                }
            }
        } catch (RuntimeException e) {
            synchronized (state) {
                state.draining.set(false);
                log.warn("Canvas 发送循环异常退出: device={}", deviceId, e);
                if (state.pendingFrame.get() != null && state.draining.compareAndSet(false, true)) {
                    canvasExecutor.execute(() -> drainCanvas(deviceId, state));
                } else {
                    removeIdleCanvasState(deviceId, state);
                }
            }
        }
    }

    /** Five seconds without new frames ends a reporting batch, not the Canvas session. */
    private void summarizeCanvas(String deviceId, CanvasSendState state) {
        synchronized (state) {
            long idleNanos = System.nanoTime() - state.lastSubmittedAtNanos;
            if (idleNanos < TimeUnit.SECONDS.toNanos(5) || state.draining.get()
                    || state.pendingFrame.get() != null || state.pausedFrame != null) {
                canvasExecutor.schedule(() -> summarizeCanvas(deviceId, state), 5, TimeUnit.SECONDS);
                return;
            }
            log.info("Canvas 发送汇总（队列空闲，非终端播放确认）: device={}, submitted={}, written={}, "
                            + "dropped={}, bytes={}, durationMs={}, writeMs={}",
                    deviceId, state.submittedFrames, state.writtenFrames,
                    state.submittedFrames - state.writtenFrames, state.writtenBytes,
                    TimeUnit.NANOSECONDS.toMillis(state.lastSubmittedAtNanos - state.summaryStartedAtNanos),
                    TimeUnit.NANOSECONDS.toMillis(state.writeNanos));
            state.submittedFrames = 0;
            state.writtenFrames = 0;
            state.writtenBytes = 0;
            state.writeNanos = 0;
            state.summaryScheduled = false;
            removeIdleCanvasState(deviceId, state);
        }
    }

    private boolean isCurrentConnection(String deviceId, DeviceConnection connection) {
        return connections.find(deviceId).filter(current -> current == connection).isPresent()
                && connection.isOpen();
    }

    private void resumeCanvas(String deviceId) {
        CanvasSendState state = canvasStates.get(deviceId);
        if (state == null) {
            return;
        }
        boolean start;
        synchronized (state) {
            start = state.pendingFrame.get() != null && state.draining.compareAndSet(false, true);
        }
        if (start) {
            canvasExecutor.execute(() -> drainCanvas(deviceId, state));
        }
    }

    private void removeIdleCanvasState(String deviceId, CanvasSendState state) {
        if (!state.draining.get() && state.pendingFrame.get() == null && state.pausedFrame == null
                && !state.closing && state.maxFps == null && !state.summaryScheduled) {
            canvasStates.remove(deviceId, state);
        }
    }

    private void recordDroppedCanvasFrame(String deviceId) {
        droppedCanvasFrames.computeIfAbsent(deviceId, key -> new AtomicLong()).incrementAndGet();
        totalDroppedCanvasFrames.incrementAndGet();
    }

    public long droppedCanvasFrames() {
        return totalDroppedCanvasFrames.get();
    }

    public long droppedCanvasFrames(String deviceId) {
        AtomicLong counter = droppedCanvasFrames.get(deviceId);
        return counter == null ? 0 : counter.get();
    }

    public int inFlight(String deviceId) {
        AtomicInteger counter = inFlightControl.get(deviceId);
        return counter == null ? 0 : counter.get();
    }

    /** 清理 Canvas 待发帧与会话帧率状态，供视图切换/关闭在设备确认后调用。 */
    public void clearCanvasState(String deviceId) {
        CanvasSendState state = canvasStates.get(deviceId);
        if (state == null) {
            return;
        }
        synchronized (state) {
            state.pendingFrame.set(null);
            state.pausedFrame = null;
            state.closing = false;
            state.maxFps = null;
            state.nextSendAtNanos = 0L;
            removeIdleCanvasState(deviceId, state);
        }
    }

    /** 关闭 Canvas 前冻结新帧并暂存 latest-wins 槽位，避免 close 后继续发送旧帧。 */
    public void pauseCanvasForClose(String deviceId) {
        CanvasSendState state = canvasStates.computeIfAbsent(deviceId, key -> new CanvasSendState());
        synchronized (state) {
            if (state.closing) {
                return;
            }
            state.closing = true;
            state.pausedFrame = state.pendingFrame.getAndSet(null);
        }
    }

    /** 设备拒绝/未完成 close 时恢复会话与此前最新待发帧。 */
    public void resumeCanvasAfterFailedClose(String deviceId) {
        CanvasSendState state = canvasStates.get(deviceId);
        if (state == null) {
            return;
        }
        boolean start;
        synchronized (state) {
            state.closing = false;
            if (state.pausedFrame != null) {
                state.pendingFrame.set(state.pausedFrame);
                state.pausedFrame = null;
            }
            start = state.pendingFrame.get() != null && state.draining.compareAndSet(false, true);
            removeIdleCanvasState(deviceId, state);
        }
        if (start) {
            canvasExecutor.execute(() -> drainCanvas(deviceId, state));
        }
    }

    public void forgetDevice(String deviceId) {
        inFlightControl.remove(deviceId);
        CanvasSendState canvasState = canvasStates.get(deviceId);
        if (canvasState != null) {
            synchronized (canvasState) {
                canvasState.pendingFrame.set(null);
                canvasState.pausedFrame = null;
                canvasState.closing = false;
                canvasState.maxFps = null;
                canvasState.nextSendAtNanos = 0L;
                removeIdleCanvasState(deviceId, canvasState);
            }
        }
        droppedCanvasFrames.remove(deviceId);
        canvasDataTypes.remove(deviceId);
    }

    @EventListener
    public void onDeviceDisconnected(DeviceDisconnectedEvent event) {
        forgetDevice(event.deviceId());
    }

    @EventListener
    public void onConnectionTakenOver(DeviceConnectionTakenOverEvent event) {
        CanvasSendState state = canvasStates.computeIfAbsent(event.deviceId(), key -> new CanvasSendState());
        synchronized (state) {
            // The new terminal connection renegotiates and reopens its active view after ready.
            // Never carry a queued frame into that not-yet-restored session.
            state.pendingFrame.set(null);
            state.pausedFrame = null;
            state.closing = true;
            state.maxFps = null;
            state.nextSendAtNanos = 0L;
            removeIdleCanvasState(event.deviceId(), state);
        }
        droppedCanvasFrames.remove(event.deviceId());
    }

    private static final class CanvasSendState {
        private final AtomicReference<byte[]> pendingFrame = new AtomicReference<>();
        private final AtomicBoolean draining = new AtomicBoolean();
        private volatile Integer maxFps;
        private volatile long nextSendAtNanos;
        private long submittedFrames;
        private long writtenFrames;
        private long writtenBytes;
        private long writeNanos;
        private long summaryStartedAtNanos;
        private long lastSubmittedAtNanos;
        private boolean summaryScheduled;
        private byte[] pausedFrame;
        private boolean closing;
    }

    // ── 底层写 ──────────────────────────────────────────────────────────────

    private boolean writeText(DeviceConnection connection, String json) {
        WebSocketSession session = connection.getSession();
        try {
            synchronized (session) {
                if (!session.isOpen()) {
                    return false;
                }
                session.sendMessage(new TextMessage(json));
            }
            return true;
        } catch (IOException | IllegalStateException e) {
            log.warn("发送文本消息失败: device={}, error={}", connection.getDeviceId(), e.getMessage());
            return false;
        }
    }

    private boolean writeBinary(DeviceConnection connection, byte[] frame) {
        WebSocketSession session = connection.getSession();
        try {
            synchronized (session) {
                if (!session.isOpen()) {
                    return false;
                }
                session.sendMessage(new BinaryMessage(frame));
            }
            return true;
        } catch (IOException | IllegalStateException e) {
            log.warn("发送二进制帧失败: device={}, error={}", connection.getDeviceId(), e.getMessage());
            return false;
        }
    }

    @PreDestroy
    public void shutdown() {
        canvasExecutor.shutdownNow();
    }
}
