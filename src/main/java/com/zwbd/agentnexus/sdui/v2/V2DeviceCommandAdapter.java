package com.zwbd.agentnexus.sdui.v2;

import com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts;
import com.zwbd.agentnexus.sdui.v2.audio.AudioCommandService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import com.zwbd.agentnexus.sdui.v2.display.DisplayCommandService;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** Adapts orchestration device-command operations to the v2 transport. */
@Component
public class V2DeviceCommandAdapter implements FlowRuntimePorts.DeviceCommands {

    private final DisplayCommandService display;
    private final AudioCommandService audio;
    private final DeviceConnectionRegistry connections;
    private final V2ProtocolProperties properties;
    private final CapabilityQueryService capabilities;
    private final PlatformRequestService requests;

    public V2DeviceCommandAdapter(DisplayCommandService display, AudioCommandService audio,
                                  DeviceConnectionRegistry connections, V2ProtocolProperties properties,
                                  CapabilityQueryService capabilities, PlatformRequestService requests) {
        this.display = display;
        this.audio = audio;
        this.connections = connections;
        this.properties = properties;
        this.capabilities = capabilities;
        this.requests = requests;
    }

    @Override
    public boolean isOnline(String deviceId) {
        return connections.isOnline(deviceId);
    }

    @Override
    public CompletableFuture<FlowRuntimePorts.CommandResult> showSection(
            String deviceId, Map<String, Object> section, String sceneId) {
        return display.sendSection(deviceId, section, sceneId).thenApply(V2DeviceCommandAdapter::map);
    }

    @Override
    public CompletableFuture<FlowRuntimePorts.CommandResult> requestAction(
            String deviceId, String action, Map<String, Object> parameters) {
        CapabilitySchemaV2.ActionSpec spec = capabilities.schemaOf(deviceId)
                .map(schema -> schema.action(action)).orElse(null);
        if (spec == null || !spec.usableInRequest()) {
            return CompletableFuture.completedFuture(
                    new FlowRuntimePorts.CommandResult(false, "unsupported_action"));
        }
        if (com.zwbd.agentnexus.sdui.v2.protocol.V2Names.DISPLAY_THEME_SET.equals(action)) {
            return display.setTheme(deviceId, parameters).thenApply(V2DeviceCommandAdapter::map);
        }
        return requests.send(deviceId, action, parameters).thenApply(V2DeviceCommandAdapter::map);
    }

    @Override
    public CompletableFuture<FlowRuntimePorts.CommandResult> startAudio(
            String deviceId, int sampleRate, int channels, int bitsPerSample) {
        return audio.startDownlink(deviceId, sampleRate, channels, bitsPerSample)
                .thenApply(V2DeviceCommandAdapter::map);
    }

    @Override
    public boolean sendAudio(String deviceId, byte[] pcm, Object producer) {
        return audio.sendDownlinkAudio(deviceId, pcm, producer);
    }

    @Override
    public CompletableFuture<FlowRuntimePorts.CommandResult> stopAudio(String deviceId, Object producer) {
        return audio.stopDownlink(deviceId, false, producer).thenApply(V2DeviceCommandAdapter::map);
    }

    @Override
    public void abortAudio(String deviceId, String reason, Object producer) {
        audio.abortDownlink(deviceId, reason, producer);
    }

    @Override
    public CompletableFuture<FlowRuntimePorts.CommandResult> showImage(String deviceId, Object image, String sceneId) {
        return display.showImage(deviceId, image, sceneId, false).thenApply(V2DeviceCommandAdapter::map);
    }

    @Override
    public CompletableFuture<FlowRuntimePorts.CommandResult> openCanvas(String deviceId, int width, int height,
                                                                         int[] palette, int fps, String sceneId) {
        return display.openCanvas(deviceId, width, height, palette.length, fps, palette, sceneId)
                .thenApply(V2DeviceCommandAdapter::map);
    }

    @Override
    public boolean sendCanvasFrame(String deviceId, byte[] frame) {
        return display.sendCanvasFrame(deviceId, frame);
    }

    @Override
    public CompletableFuture<FlowRuntimePorts.CommandResult> closeCanvas(String deviceId) {
        return display.closeCanvas(deviceId).thenApply(V2DeviceCommandAdapter::map);
    }

    @Override
    public int maxBinaryFrameBytes() {
        return properties.getMaxBinaryFrameBytes();
    }

    @Override
    public long requestTimeoutMs() {
        return properties.getRequestTimeoutMs();
    }

    private static FlowRuntimePorts.CommandResult map(PlatformRequestService.Outcome outcome) {
        return new FlowRuntimePorts.CommandResult(outcome.ok(), outcome.error());
    }
}
