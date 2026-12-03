package com.zwbd.agentnexus.sdui.v2.transport;

import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.capability.TerminalSchemaVersions;
import com.zwbd.agentnexus.sdui.v2.capability.SchemaKind;
import com.zwbd.agentnexus.sdui.v2.protocol.EnvelopeCodec;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent;
import com.zwbd.agentnexus.sdui.v2.session.DeviceDisconnectedEvent;
import com.zwbd.agentnexus.sdui.v2.session.PendingRequestRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 平台 → 终端 的请求发起与结果等待。
 *
 * <p>统一所有出站控制的形态：业务配置、显示、音频、系统命令都通过本服务下发，
 * 不再存在旧实现中 {@code cmd/control} + {@code cmd/control_ack} 的专用路径，也不再有
 * "服务端自行处理"的动作分支（旧的 {@code dispatchServerHandledCommand}）。</p>
 *
 * <p>生命周期遵循 04_PROTOCOL_MODEL.md：</p>
 *
 * <pre>
 * 登记 → 发送 → 收到一次性 Result(id, ok) → 完成
 *              → 超时                       → 停止录音有界重试，其余 TIMEOUT
 *              → 连接被新连接接管            → NOT_CONNECTED（不等超时）
 * </pre>
 */
@Slf4j
@Service
public class PlatformRequestService {
    private com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService audioStreams;

    @org.springframework.beans.factory.annotation.Autowired
    public void setAudioStreams(@org.springframework.context.annotation.Lazy com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService streams) {
        this.audioStreams = streams;
    }

    private com.zwbd.agentnexus.sdui.v2.display.LocalPageService localPages;
    @org.springframework.beans.factory.annotation.Autowired
    public void setLocalPages(@org.springframework.context.annotation.Lazy com.zwbd.agentnexus.sdui.v2.display.LocalPageService pages) { this.localPages = pages; }

    private RgbCommandControl rgbControl;

    @org.springframework.beans.factory.annotation.Autowired
    public void setRgbControl(RgbCommandControl control) { this.rgbControl = control; }

    private com.zwbd.agentnexus.sdui.agent.AgentLightSequenceService rgbValidation;

    @org.springframework.beans.factory.annotation.Autowired
    public void setRgbValidation(com.zwbd.agentnexus.sdui.agent.AgentLightSequenceService validation) { this.rgbValidation = validation; }

    /** 请求终态。{@code error} 取值来自 {@code ProtocolErrors}。 */
    public record Outcome(boolean ok, String error) {

        private static final Outcome SUCCESS = new Outcome(true, null);

        public static Outcome success() {
            return SUCCESS;
        }

        public static Outcome failure(String error) {
            return new Outcome(false, error);
        }

        public boolean isTimeout() {
            return ProtocolErrors.TIMEOUT.equals(error);
        }
    }

    private final CapabilityRegistryV2 capabilities;
    private final DeviceConnectionRegistry connections;
    private final PendingRequestRegistry pendingRequests;
    private final DeviceSender sender;
    private final EnvelopeCodec codec;
    private final V2ProtocolProperties properties;

    private final Map<String, CompletableFuture<Outcome>> futures = new ConcurrentHashMap<>();
    private final Map<String, Long> futureGenerations = new ConcurrentHashMap<>();
    private final Map<String, RetryRequest> retries = new ConcurrentHashMap<>();

    private record RetryRequest(JsonNode envelope, long generation, long timeoutMs, int remaining) {}

    public PlatformRequestService(DeviceConnectionRegistry connections,
                                  PendingRequestRegistry pendingRequests,
                                  DeviceSender sender,
                                  EnvelopeCodec codec,
                                  V2ProtocolProperties properties,
                                  CapabilityRegistryV2 capabilities) {
        this.capabilities = capabilities;
        this.connections = connections;
        this.pendingRequests = pendingRequests;
        this.sender = sender;
        this.codec = codec;
        this.properties = properties;
    }

    public CompletableFuture<Outcome> send(String deviceId, String name, Object body) {
        return send(deviceId, name, body, properties.getRequestTimeoutMs());
    }

    public CompletableFuture<Outcome> send(String deviceId, String name, Object body, long timeoutMs) {
        PreparedRequest request = prepare(deviceId, name, body, timeoutMs);
        request.dispatch();
        return request.result();
    }

    /** Prepares a request and captures its connection generation before any SD event wait is registered. */
    public PreparedRequest prepare(String deviceId, String name, Object body, long timeoutMs) {
        if (audioStreams != null && audioStreams.directionOf(deviceId)
                == com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService.Direction.UPLINK) {
            boolean read = name.endsWith(".get") || name.endsWith(".status");
            boolean conflict = !read && (name.startsWith("display.") || name.startsWith("business.")
                    || name.equals(V2Names.AUDIO_START) || name.equals(V2Names.AUDIO_CAPTURE_START)
                    || name.equals("audio.resource.play"));
            if (conflict) return rejected(deviceId, name, timeoutMs, ProtocolErrors.AUDIO_BUSY);
        }
        if (timeoutMs <= 0) {
            throw new IllegalArgumentException("超时时间必须大于零");
        }
        if (!connections.isOnline(deviceId)) {
            return new PreparedRequest(deviceId, name, -1, null, timeoutMs,
                    CompletableFuture.completedFuture(Outcome.failure(ProtocolErrors.NOT_CONNECTED)));
        }

        boolean negotiation = V2Names.DEVICE_SCHEMA_GET.equals(name) || V2Names.DEVICE_SCHEMAS_READY.equals(name);
        if (!negotiation && !V2Names.STORAGE_FORMAT.equals(name) && !capabilities.businessAllowed(deviceId)) {
            return rejected(deviceId, name, timeoutMs, ProtocolErrors.NOT_READY);
        }

        if (name.startsWith("feedback.rgb.") && rgbValidation != null) {
            if (!rgbValidation.supports(deviceId, name)) return rejected(deviceId, name, timeoutMs, "rgb_unsupported");
            if (body != null && !(body instanceof Map<?, ?>)) return rejected(deviceId, name, timeoutMs, "invalid_request");
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> rgbBody = body == null ? Map.of() : (Map<String, Object>) body;
                rgbValidation.preflightCommand(deviceId, name, rgbBody);
            } catch (IllegalArgumentException invalid) {
                return rejected(deviceId, name, timeoutMs, "invalid_request");
            }
        }

        boolean uiRequest = V2Names.DISPLAY_SECTION_SET.equals(name)
                || V2Names.BUSINESS_SCENES_REPLACE.equals(name);
        boolean rgbMode = "feedback.rgb.set".equals(name)
                && body instanceof Map<?, ?> params && params.containsKey("mode");
        if (uiRequest || rgbMode) {
            if (!capabilities.businessAllowed(deviceId)) {
                return rejected(deviceId, name, timeoutMs, ProtocolErrors.NOT_READY);
            }
            int uiVersion = capabilities.rawSchemaFor(deviceId,
                    SchemaKind.UI)
                    .map(schema -> schema.json().path("ui_schema_version").asInt()).orElse(0);
            if (uiVersion != TerminalSchemaVersions.UI) {
                return rejected(deviceId, name, timeoutMs, ProtocolErrors.UNSUPPORTED);
            }
        }
        if (rgbMode && !(((Map<?, ?>) body).get("mode") instanceof String mode
                && java.util.Set.of("solid", "blink", "breathe", "rainbow", "chase").contains(mode))) {
            throw new IllegalArgumentException("RGB mode 必须为 solid/blink/breathe/rainbow/chase");
        }

        if (name.startsWith("audio.capture.")) {
            var captureBody=new java.util.LinkedHashMap<String,Object>();
            if(body instanceof Map<?,?> values) values.forEach((key,value)->captureBody.put(String.valueOf(key),value));
            captureBody.putIfAbsent("mode","stream");
            body=captureBody;
        }
        if (localPages != null) body = localPages.guardBody(deviceId, name, body);
        String requestId = newRequestId();
        long generation = connections.currentGeneration(deviceId);
        JsonNode envelope = codec.encodeRequest(requestId, name, body);
        if (envelope.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 9216)
            return rejected(deviceId, name, timeoutMs, "request_too_large");
        Object guardedBody = body;
        long sentSequence = body instanceof Map<?, ?> map && map.get("expected") instanceof Map<?, ?> context
                && context.get("front_seq") instanceof Number number ? number.longValue() : -1;
        CompletableFuture<Outcome> completion = new CompletableFuture<>();
        PreparedRequest prepared = new PreparedRequest(deviceId, name, generation, envelope, timeoutMs, completion);
        prepared.exposedResult = completion.thenApply(outcome -> {
            if (localPages != null && outcome.ok()) localPages.acceptedRequest(deviceId, name, guardedBody, sentSequence);
            return outcome;
        });
        return prepared;
    }

    private PreparedRequest rejected(String deviceId, String name, long timeoutMs, String error) {
        return new PreparedRequest(deviceId, name, connections.currentGeneration(deviceId), null, timeoutMs,
                CompletableFuture.completedFuture(Outcome.failure(error)));
    }

    public final class PreparedRequest {
        private final String deviceId;
        private final String name;
        private final String requestId;
        private final long generation;
        private final JsonNode envelope;
        private final long timeoutMs;
        private final CompletableFuture<Outcome> result;
        private CompletableFuture<Outcome> exposedResult;
        private final AtomicBoolean dispatched = new AtomicBoolean();

        private PreparedRequest(String deviceId, String name, long generation, JsonNode envelope, long timeoutMs,
                                CompletableFuture<Outcome> result) {
            this.deviceId = deviceId;
            this.name = name;
            this.requestId = envelope == null ? null : envelope.path("id").asText();
            this.generation = generation;
            this.envelope = envelope;
            this.timeoutMs = timeoutMs;
            this.result = result;
            this.exposedResult = result;
        }

        public String requestId() { return requestId; }
        public long connectionGeneration() { return generation; }
        public CompletableFuture<Outcome> result() { return exposedResult; }

        public boolean dispatch() { return dispatch(()->{}); }

        public boolean dispatch(Runnable beforeWrite) {
            if (envelope == null || result.isDone()) return false;
            if (!dispatched.compareAndSet(false, true)) throw new IllegalStateException("request already dispatched");
            String requestKey = key(deviceId, requestId);
            if (!connections.isCurrent(deviceId, generation)) {
                result.complete(Outcome.failure(ProtocolErrors.NOT_CONNECTED));
                return false;
            }
            futures.put(requestKey, result);
            futureGenerations.put(requestKey, generation);
            if (V2Names.AUDIO_CAPTURE_STOP.equals(name) && properties.getAudioCaptureStopRetries() > 0) {
                retries.put(requestKey, new RetryRequest(envelope, generation, timeoutMs,
                        properties.getAudioCaptureStopRetries()));
            }
            pendingRequests.register(deviceId, requestId, name, timeoutMs);
            boolean sent = rgbControl != null && name.startsWith("feedback.rgb.")
                    ? rgbControl.send(deviceId, () -> sender.sendControl(deviceId, envelope, generation, beforeWrite))
                    : sender.sendControl(deviceId, envelope, generation, beforeWrite);
            if (!sent) {
                pendingRequests.complete(deviceId, requestId, false, ProtocolErrors.QUEUE_FULL);
                settle(requestKey, Outcome.failure(ProtocolErrors.QUEUE_FULL));
                log.warn("平台请求发送失败: device={}, name={}, id={}, error={}",
                        deviceId, name, requestId, ProtocolErrors.QUEUE_FULL);
                return false;
            }
            log.debug("平台请求已下发: device={}, name={}, id={}", deviceId, name, requestId);
            return true;
        }

        /** Cancels local result tracking and ensures a late terminal result is ignored. */
        public void cancel() {
            if (requestId == null) return;
            String requestKey = key(deviceId, requestId);
            pendingRequests.complete(deviceId, requestId, false, ProtocolErrors.CANCELLED);
            if (dispatched.get()) settle(requestKey, Outcome.failure(ProtocolErrors.CANCELLED));
            else result.complete(Outcome.failure(ProtocolErrors.CANCELLED));
        }
    }

    /** 终端返回结果时由路由器调用。 */
    public synchronized void onResult(String deviceId, String id, boolean ok, String error) {
        onResult(deviceId, -1, id, ok, error);
    }

    /** A result is accepted only from the connection generation that dispatched its request. */
    public synchronized void onResult(String deviceId, long generation, String id, boolean ok, String error) {
        String requestKey = key(deviceId, id);
        Long expectedGeneration = futureGenerations.get(requestKey);
        if (expectedGeneration == null || (generation >= 0 && expectedGeneration != generation)) {
            log.debug("丢弃旧连接或未登记的请求结果: device={}, generation={}, id={}", deviceId, generation, id);
            return;
        }
        pendingRequests.complete(deviceId, id, ok, error)
                .ifPresentOrElse(
                        completion -> settle(requestKey,
                                new Outcome(completion.ok(), completion.error())),
                        () -> log.debug("收到未登记的请求结果（迟到或已在接管时结束）: device={}, id={}", deviceId, id));
    }

    /**
     * 连接被新连接接管：旧连接上所有未完成请求立即结束。
     *
     * <p>04_PROTOCOL_MODEL.md §2 要求旧连接后续消息全部忽略；若只依赖超时，
     * 调用方会在整个超时窗口内挂起。见 {@code 12_DESIGN_NOTES.md} §4.1。</p>
     */
    @EventListener
    public synchronized void onConnectionTakenOver(DeviceConnectionTakenOverEvent event) {
        List<PendingRequestRegistry.Completion> completions =
                pendingRequests.failAll(event.deviceId(), ProtocolErrors.NOT_CONNECTED);
        for (PendingRequestRegistry.Completion completion : completions) {
            settle(key(completion.deviceId(), completion.id()),
                    Outcome.failure(ProtocolErrors.NOT_CONNECTED));
        }
    }

    @EventListener
    public synchronized void onDisconnected(DeviceDisconnectedEvent event) {
        List<PendingRequestRegistry.Completion> completions =
                pendingRequests.failAll(event.deviceId(), ProtocolErrors.NOT_CONNECTED);
        for (PendingRequestRegistry.Completion completion : completions) {
            settle(key(completion.deviceId(), completion.id()), Outcome.failure(ProtocolErrors.NOT_CONNECTED));
        }
    }

    @Scheduled(fixedDelayString = "${sdui.v2.request-timeout-scan-ms:1000}")
    public synchronized void sweepTimeouts() {
        List<PendingRequestRegistry.Completion> expired = pendingRequests.sweep();
        for (PendingRequestRegistry.Completion completion : expired) {
            String requestKey = key(completion.deviceId(), completion.id());
            RetryRequest retry = retries.get(requestKey);
            if (retry != null && retry.remaining() > 0) {
                if (!connections.isCurrent(completion.deviceId(), retry.generation())) {
                    settle(requestKey, Outcome.failure(ProtocolErrors.NOT_CONNECTED));
                    continue;
                }
                // Keep the original id: a delayed acknowledgement still completes this logical request.
                retries.put(requestKey, new RetryRequest(retry.envelope(), retry.generation(),
                        retry.timeoutMs(), retry.remaining() - 1));
                pendingRequests.register(completion.deviceId(), completion.id(), completion.name(), retry.timeoutMs());
                if (!sender.sendControl(completion.deviceId(), retry.envelope(), retry.generation())) {
                    pendingRequests.complete(completion.deviceId(), completion.id(), false, ProtocolErrors.QUEUE_FULL);
                    settle(requestKey, Outcome.failure(ProtocolErrors.QUEUE_FULL));
                } else {
                    log.warn("停止录音确认超时，重试请求: device={}, id={}, remaining={}",
                            completion.deviceId(), completion.id(), retry.remaining() - 1);
                }
                continue;
            }
            settle(key(completion.deviceId(), completion.id()), Outcome.failure(ProtocolErrors.TIMEOUT));
            log.warn("平台请求超时: device={}, name={}, id={}",
                    completion.deviceId(), completion.name(), completion.id());
        }
    }

    public int pendingCount() {
        return pendingRequests.pendingCount();
    }

    public int pendingCount(String deviceId) {
        return pendingRequests.pendingCount(deviceId);
    }

    private void settle(String key, Outcome outcome) {
        retries.remove(key);
        futureGenerations.remove(key);
        CompletableFuture<Outcome> future = futures.remove(key);
        if (future != null) {
            future.complete(outcome);
        }
    }

    private static String key(String deviceId, String requestId) {
        return deviceId + '|' + requestId;
    }

    private static String newRequestId() {
        return "req-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}
