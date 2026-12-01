package com.zwbd.agentnexus.sdui.v2.display;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.resource.catalog.ScreenImageCodec;
import com.zwbd.agentnexus.sdui.v2.protocol.BinaryDataType;
import com.zwbd.agentnexus.sdui.v2.protocol.SdResourceBlockCodec;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.resource.SdCommandService;
import com.zwbd.agentnexus.sdui.v2.resource.SdEventAwaiter;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.session.DeviceDisconnectedEvent;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceSender;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import com.zwbd.agentnexus.sdui.v2.transport.V2Contexts;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** PNG/JPEG transactions: begin acceptance never changes the remembered view or rules. */
@Service
@RequiredArgsConstructor
public class NetworkImageService implements V2Contexts.EventSink {
    private final PlatformRequestService requests;
    private final SdCommandService correlated;
    private final SdEventAwaiter events;
    private final DeviceConnectionRegistry connections;
    private final DeviceSender sender;
    private final DisplaySessionService sessions;
    private final SectionViewResolver sections;
    private final com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope tenant;
    private final com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry scenes;
    private LocalPageService localPages;
    @org.springframework.beans.factory.annotation.Autowired
    public void setLocalPages(LocalPageService pages) { this.localPages = pages; }
    private final Map<String, Transfer> active = new ConcurrentHashMap<>();
    private final java.util.concurrent.ExecutorService workers = new java.util.concurrent.ThreadPoolExecutor(
            2, 4, 30, TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(32), task -> {
                Thread thread = new Thread(task, "sdui-network-image"); thread.setDaemon(true); return thread;
            }, new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());

    @jakarta.annotation.PreDestroy
    public void close() { active.keySet().forEach(this::invalidate); workers.shutdownNow(); }

    private static final class Transfer {
        final String id = UUID.randomUUID().toString().replace("-", "");
        final long generation;
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(80);
        volatile String requestId;
        volatile int size;
        JsonNode latest;
        boolean cancelled;
        Transfer(long generation) { this.generation = generation; }
    }

    @Override public List<String> names() { return List.of(V2Names.DISPLAY_IMAGE_STATE); }

    @Override public void onEvent(V2Contexts.EventContext context) {
        events.onEvent(context);
        Transfer transfer = active.get(context.deviceId());
        JsonNode body = context.body();
        if (transfer == null || !connections.isCurrent(context.deviceId(), context.generation())
                || transfer.generation != context.generation() || body == null
                || transfer.requestId == null || !transfer.id.equals(body.path("transfer_id").asText())
                || !transfer.requestId.equals(body.path("origin_request_id").asText())) return;
        recordState(transfer, body);
    }

    public CompletableFuture<PlatformRequestService.Outcome> show(String deviceId, Object source,
                                                                  String sceneId, boolean prepared) {
        if (!scenes.allowsView(deviceId, sceneId)) return CompletableFuture.completedFuture(
                PlatformRequestService.Outcome.failure("scene_busy"));
        Transfer transfer = new Transfer(connections.currentGeneration(deviceId));
        if (active.putIfAbsent(deviceId, transfer) != null) return CompletableFuture.completedFuture(
                PlatformRequestService.Outcome.failure("busy"));
        String owner = com.zwbd.agentnexus.common.web.GlobalContext.getUserId();
        try {
            CompletableFuture<PlatformRequestService.Outcome> result = new CompletableFuture<>();
            Map<String, Object> caller = localPages == null ? null : localPages.currentExpected(deviceId);
            long sentSequence = caller == null ? -1 : ((Number) caller.get("front_seq")).longValue();
            var work = CompletableFuture.supplyAsync(() -> tenant.callWith(deviceId, () -> {
                if (owner != null && !owner.equals(com.zwbd.agentnexus.common.web.GlobalContext.getUserId()))
                    return PlatformRequestService.Outcome.failure("device_owner_changed");
                var outcome = localPages == null ? send(deviceId, source, sceneId, prepared, transfer)
                        : localPages.withExpected(deviceId, caller, () -> send(deviceId, source, sceneId, prepared, transfer));
                if (outcome.ok() && localPages != null) localPages.renderedContext(caller, sentSequence);
                return outcome;
            }), workers);
            work.whenComplete((outcome, error) -> {
                active.remove(deviceId, transfer);
                if (error == null) result.complete(outcome); else result.completeExceptionally(error);
            });
            result.whenComplete((outcome, error) -> {
                if (result.isCancelled()) synchronized (transfer) {
                    transfer.cancelled = true;
                    transfer.notifyAll();
                }
            });
            return result;
        } catch (java.util.concurrent.RejectedExecutionException busy) {
            active.remove(deviceId, transfer);
            return CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("resource_limit"));
        }
    }

    private PlatformRequestService.Outcome send(String deviceId, Object source, String sceneId,
                                                boolean prepared, Transfer transfer) {
        boolean paused = false, accepted = false, displayed = false;
        try {
            requireCurrent(deviceId, transfer);
            var info = correlated.execute(deviceId, V2Names.DISPLAY_INFO_GET, null,
                    V2Names.DISPLAY_INFO_EVENT, null, 10_000, transfer.generation).get(11, TimeUnit.SECONDS);
            if (!info.completed()) return PlatformRequestService.Outcome.failure(info.error());
            int width = info.event().path("width").asInt(), height = info.event().path("height").asInt();
            var image = prepared ? ScreenImageCodec.inspect(ScreenImageCodec.sourceBytes(source))
                    : ScreenImageCodec.prepare(source, width, height);
            if (image.width() != width || image.height() != height)
                return PlatformRequestService.Outcome.failure("image_size_mismatch");
            if (image.bytes().length > info.event().path("max_image_bytes").asInt(0))
                return PlatformRequestService.Outcome.failure("resource_limit");
            transfer.size = image.bytes().length;
            Map<String, Object> body = new java.util.LinkedHashMap<>(Map.of("format", image.format(),
                    "size", image.bytes().length, "width", width, "height", height, "transfer_id", transfer.id));
            if (sceneId != null && !sceneId.isBlank()) body.put("scene_id", sceneId);
            var begin = requests.prepare(deviceId, V2Names.DISPLAY_IMAGE_BEGIN, body, 10_000);
            if (begin.connectionGeneration() != transfer.generation) return PlatformRequestService.Outcome.failure("not_connected");
            transfer.requestId = begin.requestId();
            sender.pauseCanvasForClose(deviceId); paused = true;
            begin.dispatch();
            var result = begin.result().get(11, TimeUnit.SECONDS);
            accepted = result.ok() || "timeout".equals(result.error());
            if (!result.ok()) return result;
            byte[] bytes = image.bytes();
            for (int offset = 0; offset < bytes.length;) {
                requireCurrent(deviceId, transfer);
                int end = Math.min(bytes.length, offset + 4096);
                byte[] payload = SdResourceBlockCodec.encode(transfer.id, offset, Arrays.copyOfRange(bytes, offset, end));
                if (!sender.sendBinary(deviceId, BinaryDataType.IMAGE, payload, transfer.generation))
                    return PlatformRequestService.Outcome.failure("queue_full");
                JsonNode state = awaitState(deviceId, transfer, end, false);
                String error = stateError(state);
                if (error != null) return PlatformRequestService.Outcome.failure(error);
                if (state.path("offset").asLong(-1) < end) return PlatformRequestService.Outcome.failure("invalid_image_offset");
                offset = end;
            }
            JsonNode state = awaitState(deviceId, transfer, bytes.length, true);
            String error = stateError(state);
            if (error != null) return PlatformRequestService.Outcome.failure(error);
            if (!"displayed".equals(state.path("state").asText())) return PlatformRequestService.Outcome.failure("display_unconfirmed");
            requireCurrent(deviceId, transfer);
            synchronized (sessions.snapshot(deviceId)) {
                requireCurrent(deviceId, transfer);
                sessions.rememberImage(deviceId, new DisplaySessionService.ImageSnapshot(
                        new DisplaySessionService.ImageSpec(width, height, image.format(), bytes.length), bytes));
                sections.forget(deviceId);
                sessions.rememberScene(deviceId, sceneId);
                scenes.viewAccepted(deviceId, sceneId);
                sender.clearCanvasState(deviceId);
            }
            displayed = true;
            return PlatformRequestService.Outcome.success();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt(); return PlatformRequestService.Outcome.failure("interrupted");
        } catch (Exception error) {
            Throwable cause = error;
            while (cause.getCause() != null) cause = cause.getCause();
            return PlatformRequestService.Outcome.failure(cause instanceof java.util.concurrent.TimeoutException
                    ? "timeout" : cause.getMessage() == null ? "display_failed" : cause.getMessage());
        } finally {
            if (!displayed && accepted && connections.isCurrent(deviceId, transfer.generation)
                    && active.get(deviceId) == transfer) {
                // end cancels receiving only. A decoding task may return busy and is never declared successful here.
                requests.send(deviceId, V2Names.DISPLAY_IMAGE_END, null);
            }
            active.remove(deviceId, transfer);
            if (paused && !displayed) sender.resumeCanvasAfterFailedClose(deviceId);
        }
    }

    private JsonNode awaitState(String deviceId, Transfer transfer, long offset, boolean terminal) throws Exception {
        for (int attempt = 0; attempt < 3; attempt++) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            synchronized (transfer) {
                while (true) {
                    requireCurrent(deviceId, transfer);
                    JsonNode state = transfer.latest;
                    if (state != null && (stateError(state) != null || (terminal
                            ? "displayed".equals(state.path("state").asText())
                            : state.path("offset").asLong(-1) >= offset))) return state;
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) break;
                    TimeUnit.NANOSECONDS.timedWait(transfer, remaining);
                }
            }
            var queried = correlated.execute(deviceId, V2Names.DISPLAY_IMAGE_STATUS, null,
                    V2Names.DISPLAY_IMAGE_STATE, null, 5_000, transfer.generation).get(6, TimeUnit.SECONDS);
            if (!queried.completed()) throw new IllegalStateException(queried.error());
            JsonNode body = queried.event();
            if (!transfer.id.equals(body.path("transfer_id").asText())
                    || !transfer.requestId.equals(body.path("origin_request_id").asText()))
                throw new IllegalStateException("image_transfer_replaced");
            recordState(transfer, body);
            synchronized (transfer) {
                JsonNode latest = transfer.latest;
                if (stateError(latest) != null || (terminal ? "displayed".equals(latest.path("state").asText())
                        : latest.path("offset").asLong(-1) >= offset)) return latest;
            }
        }
        throw new java.util.concurrent.TimeoutException("display image state timed out");
    }

    private static void recordState(Transfer transfer, JsonNode body) {
        synchronized (transfer) {
            if (transfer.latest != null && (stateError(transfer.latest) != null
                    || "displayed".equals(transfer.latest.path("state").asText()))) return;
            JsonNode offset = body.get("offset");
            JsonNode size = body.get("size");
            String state = body.path("state").asText();
            boolean valid = offset != null && offset.isIntegralNumber() && offset.canConvertToLong()
                    && offset.asLong() >= 0 && offset.asLong() <= transfer.size
                    && size != null && size.isIntegralNumber() && size.canConvertToInt() && size.asInt() == transfer.size
                    && List.of("receiving", "decoding", "displayed", "failed", "cancelled").contains(state)
                    && (!"displayed".equals(state) || offset.asLong() == transfer.size);
            if (!valid) {
                transfer.latest = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                        .put("state", "failed").put("error", "invalid_image_state");
            } else if (transfer.latest == null || stateError(body) != null
                    || offset.asLong() >= transfer.latest.path("offset").asLong(-1)) {
                transfer.latest = body.deepCopy();
            }
            transfer.notifyAll();
        }
    }

    private static String stateError(JsonNode state) {
        String status = state.path("state").asText();
        if (state.hasNonNull("error")) return state.path("error").asText();
        return "failed".equals(status) || "cancelled".equals(status) ? status : null;
    }

    private void requireCurrent(String deviceId, Transfer transfer) {
        if (System.nanoTime() >= transfer.deadline) throw new IllegalStateException("timeout");
        if (transfer.cancelled || active.get(deviceId) != transfer
                || !connections.isCurrent(deviceId, transfer.generation)) throw new IllegalStateException("image_transfer_cancelled");
    }

    public void invalidate(String deviceId) {
        Transfer transfer = active.remove(deviceId);
        if (transfer != null) synchronized (transfer) { transfer.cancelled = true; transfer.notifyAll(); }
    }
    @EventListener public void disconnected(DeviceDisconnectedEvent event) { invalidate(event.deviceId()); }
    @EventListener public void takenOver(DeviceConnectionTakenOverEvent event) { invalidate(event.deviceId()); }
}
