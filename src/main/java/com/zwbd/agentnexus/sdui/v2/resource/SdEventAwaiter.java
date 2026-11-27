package com.zwbd.agentnexus.sdui.v2.resource;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent;
import com.zwbd.agentnexus.sdui.v2.session.DeviceDisconnectedEvent;
import com.zwbd.agentnexus.sdui.v2.transport.V2Contexts;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Connection-scoped correlation for asynchronous SD state events and binary block ACKs. */
@Slf4j
@Component
public class SdEventAwaiter {
    private final DeviceConnectionRegistry connections;
    private final Map<RequestKey, RequestWait> requests = new ConcurrentHashMap<>();
    private final Map<BlockKey, BlockWait> blocks = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<JsonNode>> formatResults = new ConcurrentHashMap<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "sdui-sd-event-timeouts");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService eventContinuations = Executors.newFixedThreadPool(4, task -> {
        Thread thread = new Thread(task, "sdui-sd-event-continuations");
        thread.setDaemon(true);
        return thread;
    });

    public SdEventAwaiter(DeviceConnectionRegistry connections) {
        this.connections = connections;
    }

    public RequestWait registerRequest(String deviceId, long generation, String requestId,
                                       String eventName, String sha256, long timeoutMs) {
        if (timeoutMs <= 0 || requestId == null || requestId.isBlank()) {
            throw new IllegalArgumentException("Invalid SD event correlation request");
        }
        RequestKey key = new RequestKey(deviceId, generation, requestId);
        RequestWait wait = new RequestWait(key, eventName, sha256);
        if (requests.putIfAbsent(key, wait) != null) throw new IllegalStateException("SD request id already awaited");
        wait.timeout = timer.schedule(() -> {
            if (requests.remove(key, wait)) wait.event.completeExceptionally(new TimeoutException("SD event timed out"));
        }, timeoutMs, TimeUnit.MILLISECONDS);
        wait.event.whenComplete((ignored, error) -> removeRequest(key, wait));
        return wait;
    }

    public BlockWait registerBlock(String deviceId, long generation, String transferId, String sha256,
                                   long expectedOffset, long timeoutMs) {
        if (expectedOffset < 0 || expectedOffset > 0xffff_ffffL || timeoutMs <= 0) {
            throw new IllegalArgumentException("Invalid SD block ACK expectation");
        }
        BlockKey key = new BlockKey(deviceId, generation, transferId, sha256);
        BlockWait wait = new BlockWait(key, expectedOffset);
        if (blocks.putIfAbsent(key, wait) != null) throw new IllegalStateException("SD block ACK already awaited");
        wait.timeout = timer.schedule(() -> {
            if (blocks.remove(key, wait)) wait.event.completeExceptionally(new TimeoutException("SD block ACK timed out"));
        }, timeoutMs, TimeUnit.MILLISECONDS);
        wait.event.whenComplete((ignored, error) -> removeBlock(key, wait));
        return wait;
    }

    public void onEvent(V2Contexts.EventContext context) {
        boolean diagnosticEvent = "storage.status".equals(context.name()) || "resource.inventory".equals(context.name());
        if (!connections.isCurrent(context.deviceId(), context.generation())) {
            if (diagnosticEvent) log.warn("SD query event ignored: device={}, event={}, connectionGeneration={}, stage=event_correlation, reason=stale_connection",
                    context.deviceId(), context.name(), context.generation());
            return;
        }
        JsonNode body = context.body();
        if ("storage.format.result".equals(context.name())) {
            String requestIdForFormat = text(body, "request_id");
            CompletableFuture<JsonNode> result = requestIdForFormat == null ? null : formatResults.get(
                    context.deviceId() + ":" + context.generation() + ":" + requestIdForFormat);
            if (result != null) eventContinuations.execute(() -> result.complete(body));
            return;
        }
        if (diagnosticEvent) {
            log.info("SD query event received: device={}, event={}, connectionGeneration={}, fields={}",
                    context.deviceId(), context.name(), context.generation(), diagnosticFields(body));
        }
        String requestId = text(body, "request_id");
        String sha256 = text(body, "sha256");
        if (requestId != null && !requestId.isEmpty()) {
            RequestKey key = new RequestKey(context.deviceId(), context.generation(), requestId);
            RequestWait wait = requests.get(key);
            if (wait != null && wait.eventName.equals(context.name())
                    && (wait.sha256 == null || wait.sha256.equals(sha256))) {
                eventContinuations.execute(() -> wait.event.complete(body));
            } else if (diagnosticEvent) {
                log.warn("SD query event ignored: device={}, event={}, requestId={}, connectionGeneration={}, stage=event_correlation, reason=no_matching_waiter",
                        context.deviceId(), context.name(), requestId, context.generation());
            }
            return;
        }
        if (diagnosticEvent) log.warn("SD query event ignored: device={}, event={}, connectionGeneration={}, stage=event_correlation, reason=missing_request_id",
                context.deviceId(), context.name(), context.generation());
        if ("resource.transfer.state".equals(context.name())) {
            BlockKey key = new BlockKey(context.deviceId(), context.generation(), text(body, "transfer_id"), sha256);
            BlockWait wait = blocks.get(key);
            if (wait != null) {
                BlockAcknowledgement ack = new BlockAcknowledgement(body, wait.expectedOffset,
                        unsigned32(body == null ? null : body.get("safe_offset")));
                eventContinuations.execute(() -> wait.event.complete(ack));
            }
        }
    }

    public CompletableFuture<JsonNode> awaitFormatResult(String deviceId, long generation, String requestId,
                                                           long timeoutMs) {
        String key = deviceId + ":" + generation + ":" + requestId;
        CompletableFuture<JsonNode> result = new CompletableFuture<>();
        if (formatResults.putIfAbsent(key, result) != null) throw new IllegalStateException("Format result already awaited");
        var timeout = timer.schedule(() -> result.completeExceptionally(new TimeoutException("Format result timed out")),
                timeoutMs, TimeUnit.MILLISECONDS);
        result.whenComplete((ignored, error) -> {
            formatResults.remove(key, result);
            timeout.cancel(false);
        });
        return result;
    }

    public void cancelFormatResult(String deviceId, long generation, String requestId) {
        CompletableFuture<JsonNode> result = formatResults.get(deviceId + ":" + generation + ":" + requestId);
        if (result != null) result.cancel(false);
    }

    private static Map<String, Object> diagnosticFields(JsonNode body) {
        Map<String, Object> fields = new java.util.LinkedHashMap<>();
        for (String name : java.util.List.of("request_id", "state", "supported", "capacity_bytes", "free_bytes",
                "generation", "resource_limit", "max_resource_bytes", "max_chunk_bytes", "max_open_files", "start", "next")) {
            JsonNode value = body == null ? null : body.get(name);
            fields.put(name, value == null ? "<missing>" : value.toString());
        }
        fields.put("pendingTransferPresent", body != null && body.has("pending_transfer"));
        fields.put("pendingTransferActive", body != null && body.hasNonNull("pending_transfer"));
        JsonNode items = body == null ? null : body.get("items");
        fields.put("itemCount", items != null && items.isArray() ? items.size() : "<missing_or_invalid>");
        return fields;
    }

    public void cancel(RequestWait wait) {
        if (wait != null) {
            requests.remove(wait.key, wait);
            eventContinuations.execute(() -> wait.event.cancel(false));
        }
    }

    public void cancel(BlockWait wait) {
        if (wait != null) {
            blocks.remove(wait.key, wait);
            eventContinuations.execute(() -> wait.event.cancel(false));
        }
    }

    @EventListener
    public void onDisconnected(DeviceDisconnectedEvent event) { cancelDevice(event.deviceId()); }

    @EventListener
    public void onTakenOver(DeviceConnectionTakenOverEvent event) { cancelDevice(event.deviceId()); }

    private void cancelDevice(String deviceId) {
        requests.values().stream().filter(wait -> wait.key.deviceId.equals(deviceId)).toList().forEach(this::cancel);
        blocks.values().stream().filter(wait -> wait.key.deviceId.equals(deviceId)).toList().forEach(this::cancel);
        formatResults.forEach((key, result) -> {
            if (key.startsWith(deviceId + ":")) result.completeExceptionally(new java.util.concurrent.CancellationException("Device disconnected"));
        });
    }

    private void removeRequest(RequestKey key, RequestWait wait) {
        requests.remove(key, wait);
        if (wait.timeout != null) wait.timeout.cancel(false);
    }

    private void removeBlock(BlockKey key, BlockWait wait) {
        blocks.remove(key, wait);
        if (wait.timeout != null) wait.timeout.cancel(false);
    }

    @PreDestroy
    public void close() { timer.shutdownNow(); eventContinuations.shutdownNow(); }

    private static String text(JsonNode body, String field) {
        JsonNode value = body == null ? null : body.get(field);
        return value == null || !value.isTextual() ? null : value.asText();
    }

    private static Long unsigned32(JsonNode value) {
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) return null;
        long number = value.longValue();
        return number >= 0 && number <= 0xffff_ffffL ? number : null;
    }

    private record RequestKey(String deviceId, long generation, String requestId) {}
    private record BlockKey(String deviceId, long generation, String transferId, String sha256) {}

    public static final class RequestWait {
        private final RequestKey key;
        private final String eventName;
        private final String sha256;
        private final CompletableFuture<JsonNode> event = new CompletableFuture<>();
        private java.util.concurrent.ScheduledFuture<?> timeout;
        private RequestWait(RequestKey key, String eventName, String sha256) {
            this.key = key; this.eventName = eventName; this.sha256 = sha256;
        }
        public CompletableFuture<JsonNode> event() { return event; }
    }

    public static final class BlockWait {
        private final BlockKey key;
        private final long expectedOffset;
        private final CompletableFuture<BlockAcknowledgement> event = new CompletableFuture<>();
        private java.util.concurrent.ScheduledFuture<?> timeout;
        private BlockWait(BlockKey key, long expectedOffset) { this.key = key; this.expectedOffset = expectedOffset; }
        public CompletableFuture<BlockAcknowledgement> event() { return event; }
    }

    public record BlockAcknowledgement(JsonNode body, long expectedOffset, Long reportedOffset) {
        public boolean confirmsExpectedOffset() { return reportedOffset != null && reportedOffset == expectedOffset; }
    }
}
