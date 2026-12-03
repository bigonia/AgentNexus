package com.zwbd.agentnexus.sdui.v2.resource;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import com.zwbd.agentnexus.sdui.v2.protocol.BinaryDataType;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;
import com.zwbd.agentnexus.sdui.v2.protocol.SdResourceBlockCodec;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceSender;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService.Outcome;
import org.springframework.stereotype.Service;
import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Shared result/event correlation for SD operations and display/audio status queries. */
@Slf4j
@Service
public class SdCommandService {
    private final PlatformRequestService requests;
    private final SdEventAwaiter awaiter;
    private final DeviceSender sender;
    private final CapabilityRegistryV2 capabilities;

    public SdCommandService(PlatformRequestService requests, SdEventAwaiter awaiter, DeviceSender sender,
                            CapabilityRegistryV2 capabilities) {
        this.requests = requests;
        this.awaiter = awaiter;
        this.sender = sender;
        this.capabilities = capabilities;
    }

    public CompletableFuture<CommandOutcome> execute(String deviceId, String name, Object body,
                                                       String expectedEvent, String expectedSha256,
                                                       long timeoutMs) {
        return execute(deviceId, name, body, expectedEvent, expectedSha256, timeoutMs, null);
    }

    public CompletableFuture<CommandOutcome> execute(String deviceId, String name, Object body,
                                                       String expectedEvent, String expectedSha256,
                                                       long timeoutMs, Long expectedGeneration) {
        boolean diagnosticQuery = V2Names.STORAGE_STATUS_GET.equals(name) || V2Names.RESOURCE_INVENTORY_GET.equals(name);
        if (!supported(deviceId, name, expectedEvent)) {
            if (diagnosticQuery) log.warn("SD query rejected: device={}, command={}, stage=capability_check, error=unsupported", deviceId, name);
            return CompletableFuture.completedFuture(new CommandOutcome(null, -1, false,
                    ProtocolErrors.UNSUPPORTED, null));
        }
        PlatformRequestService.PreparedRequest request = requests.prepare(deviceId, name, body, timeoutMs);
        if (expectedGeneration != null && request.connectionGeneration() != expectedGeneration) {
            return CompletableFuture.completedFuture(new CommandOutcome(request.requestId(), request.connectionGeneration(),
                    false, ProtocolErrors.NOT_CONNECTED, null));
        }
        if (diagnosticQuery) {
            log.info("SD query prepared: device={}, command={}, requestId={}, connectionGeneration={}, expectedEvent={}, timeoutMs={}",
                    deviceId, name, request.requestId(), request.connectionGeneration(), expectedEvent, timeoutMs);
            request.result().whenComplete((result, error) -> {
                if (error != null) {
                    log.warn("SD query result failed: device={}, command={}, requestId={}, stage=request_result", deviceId, name, request.requestId(), error);
                } else {
                    log.info("SD query result: device={}, command={}, requestId={}, connectionGeneration={}, ok={}, error={}",
                            deviceId, name, request.requestId(), request.connectionGeneration(), result.ok(), result.error());
                }
            });
        }
        if (request.result().isDone()) return request.result().thenApply(result -> outcome(request, result, null));
        SdEventAwaiter.RequestWait event = awaiter.registerRequest(deviceId, request.connectionGeneration(),
                request.requestId(), expectedEvent, expectedSha256, timeoutMs);
        request.result().whenComplete((result, error) -> {
            if (error != null || result == null || (!result.ok()
                    && !ProtocolErrors.GENERATION_CHANGED.equals(result.error()))) awaiter.cancel(event);
        });
        request.dispatch();
        return request.result().thenComposeAsync(result -> {
            if (!result.ok() && !ProtocolErrors.GENERATION_CHANGED.equals(result.error())) {
                awaiter.cancel(event);
                return CompletableFuture.completedFuture(outcome(request, result, null));
            }
            return event.event().thenApply(bodyNode -> outcome(request, result, bodyNode))
                    .exceptionally(error -> {
                        if (diagnosticQuery) log.warn("SD query event wait failed: device={}, command={}, requestId={}, connectionGeneration={}, stage=correlated_event, expectedEvent={}, error={}",
                                deviceId, name, request.requestId(), request.connectionGeneration(), expectedEvent, errorCode(error));
                        request.cancel();
                        return outcome(request, Outcome.failure(errorCode(error)), null);
                    });
        });
    }

    /** Returns after the one-shot result while retaining the correlated state event for background tracking. */
    public CompletableFuture<AcceptedCommand> executeAccepted(String deviceId, String name, Object body,
                                                               String expectedEvent, String expectedSha256,
                                                               long timeoutMs) {
        return executeAccepted(deviceId, name, body, expectedEvent, expectedSha256, timeoutMs, null);
    }

    public CompletableFuture<AcceptedCommand> executeAccepted(String deviceId, String name, Object body,
                                                               String expectedEvent, String expectedSha256,
                                                               long timeoutMs, Long expectedGeneration) {
        if (!supported(deviceId, name, expectedEvent)) {
            return CompletableFuture.completedFuture(new AcceptedCommand(null, -1, false,
                    ProtocolErrors.UNSUPPORTED, CompletableFuture.completedFuture(null)));
        }
        PlatformRequestService.PreparedRequest request = requests.prepare(deviceId, name, body, expectedGeneration == null ? timeoutMs : Math.min(timeoutMs, 10_000));
        if (expectedGeneration != null && request.connectionGeneration() != expectedGeneration) {
            return CompletableFuture.completedFuture(new AcceptedCommand(request.requestId(), request.connectionGeneration(),
                    false, ProtocolErrors.NOT_CONNECTED, CompletableFuture.completedFuture(null)));
        }
        if (request.result().isDone()) {
            return request.result().thenApply(result -> new AcceptedCommand(request.requestId(),
                    request.connectionGeneration(), result.ok(), result.error(), CompletableFuture.completedFuture(null)));
        }
        SdEventAwaiter.RequestWait event = awaiter.registerRequest(deviceId, request.connectionGeneration(),
                request.requestId(), expectedEvent, expectedSha256, timeoutMs);
        request.result().whenComplete((result, error) -> {
            if (error != null || result == null || !result.ok()) awaiter.cancel(event);
        });
        request.dispatch();
        return request.result().thenApplyAsync(result -> {
            if (!result.ok()) {
                awaiter.cancel(event);
                return new AcceptedCommand(request.requestId(), request.connectionGeneration(), false,
                        result.error(), CompletableFuture.completedFuture(null));
            }
            return new AcceptedCommand(request.requestId(), request.connectionGeneration(), true, null, event.event());
        });
    }

    public CompletableFuture<SdEventAwaiter.BlockAcknowledgement> sendBlock(String deviceId, long generation,
                                                                              String transferId, String sha256,
                                                                              long offset, byte[] data,
                                                                              long timeoutMs) {
        CapabilitySchemaV2 schema = capabilities.schemaFor(deviceId).orElse(null);
        CapabilitySchemaV2.ActionSpec begin = schema == null ? null : schema.action(V2Names.RESOURCE_TRANSFER_BEGIN);
        if (begin == null || !begin.usableInRequest() || schema.events() == null
                || !schema.events().contains(V2Names.RESOURCE_TRANSFER_STATE_EVENT)) {
            return CompletableFuture.failedFuture(new IllegalStateException(ProtocolErrors.UNSUPPORTED));
        }
        byte[] payload = SdResourceBlockCodec.encode(transferId, offset, data);
        long expectedOffset = offset + data.length;
        SdEventAwaiter.BlockWait wait = awaiter.registerBlock(deviceId, generation, transferId, sha256,
                expectedOffset, timeoutMs);
        if (!sender.sendBinary(deviceId, BinaryDataType.SD_RESOURCE_BLOCK, payload, generation)) {
            awaiter.cancel(wait);
            return CompletableFuture.failedFuture(new IllegalStateException(ProtocolErrors.QUEUE_FULL));
        }
        return wait.event().orTimeout(timeoutMs, TimeUnit.MILLISECONDS).whenComplete((ignored, error) -> {
            if (error != null) awaiter.cancel(wait);
        });
    }

    private static CommandOutcome outcome(PlatformRequestService.PreparedRequest request, Outcome result,
                                          JsonNode event) {
        return new CommandOutcome(request.requestId(), request.connectionGeneration(), result.ok(), result.error(), event);
    }

    private static String errorCode(Throwable throwable) {
        Throwable cause = throwable instanceof CompletionException && throwable.getCause() != null
                ? throwable.getCause() : throwable;
        return cause instanceof TimeoutException ? ProtocolErrors.TIMEOUT : ProtocolErrors.NOT_CONNECTED;
    }

    private boolean supported(String deviceId, String command, String eventName) {
        CapabilitySchemaV2 schema = capabilities.schemaFor(deviceId).orElse(null);
        if (schema == null || schema.action(command) == null || !schema.action(command).usableInRequest()
                || schema.events() == null
                || !schema.events().contains(eventName)) return false;
        // The negotiated action and its correlated event are the capability source.
        // Family-level helpers over-gate independent operations (for example image show
        // when display status has not been delivered by the terminal yet).
        return command.startsWith("audio.recording.") || command.startsWith("time.") || command.startsWith("feedback.rgb.sync.") || V2Names.AUDIO_PLAYBACK_STATUS.equals(command) || command.startsWith("display.lua.") || V2Names.DISPLAY_IMAGE_STATUS.equals(command) || V2Names.DISPLAY_INFO_GET.equals(command) || command.startsWith("resource.") || command.startsWith("storage.status.")
                || command.startsWith("display.resource.") || command.startsWith("audio.resource.");
    }

    public record CommandOutcome(String requestId, long connectionGeneration, boolean resultOk,
                                 String error, JsonNode event) {
        public boolean completed() { return resultOk && event != null; }
    }

    public record AcceptedCommand(String requestId, long connectionGeneration, boolean accepted,
                                  String error, CompletableFuture<JsonNode> stateEvent) {}
}
