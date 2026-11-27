package com.zwbd.agentnexus.sdui.v2.debug;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.capability.contract.CapabilityManagementQuery;
import com.zwbd.agentnexus.sdui.orchestration.contract.ScreenOwnership;
import com.zwbd.agentnexus.sdui.v2.display.DisplayCommandService;
import com.zwbd.agentnexus.sdui.v2.display.DisplaySessionService;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService;
import com.zwbd.agentnexus.sdui.v2.display.SectionViewResolver;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DebugManagementServiceTest {

    private CapabilityManagementQuery capabilities;
    private DisplaySessionService displaySessions;
    private SectionViewResolver sectionViews;
    private ScreenOwnership ownership;
    private AudioStreamService audioStreams;
    private com.zwbd.agentnexus.sdui.orchestration.contract.ProviderRegistry providers;
    private com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts.RecordedAudio recordings;
    private DebugManagementService service;
    private BusinessConfigService businessConfigs;
    private com.zwbd.agentnexus.sdui.device.contract.OwnedDeviceQuery ownedDevices;

    @BeforeEach
    void setUp() {
        businessConfigs = mock(BusinessConfigService.class);
        ownedDevices = mock(com.zwbd.agentnexus.sdui.device.contract.OwnedDeviceQuery.class);
        when(ownedDevices.findOwned("device-1")).thenReturn(Optional.of(
                mock(com.zwbd.agentnexus.sdui.device.model.DeviceProfile.class)));
        capabilities = mock(CapabilityManagementQuery.class);
        displaySessions = mock(DisplaySessionService.class);
        sectionViews = mock(SectionViewResolver.class);
        ownership = mock(ScreenOwnership.class);
        audioStreams = mock(AudioStreamService.class);
        providers = mock(com.zwbd.agentnexus.sdui.orchestration.contract.ProviderRegistry.class);
        recordings = mock(com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts.RecordedAudio.class);
        service = new DebugManagementService(mock(PlatformRequestDispatcher.class), mock(DebugStorageService.class), capabilities,
                displaySessions, mock(DisplayCommandService.class), sectionViews,
                mock(PrimaryViewPublisher.class), ownership, mock(DebugRequestJournal.class),
                businessConfigs, audioStreams, mock(PlatformRequestService.class),
                mock(com.zwbd.agentnexus.sdui.v2.transport.DeviceSender.class),
                mock(com.zwbd.agentnexus.sdui.v2.transport.SduiV2MessageRouter.class),
                providers, recordings, ownedDevices);
    }

    @Test
    void availableRequestsContainsOnlyPlatformDebugOperations() {
        when(capabilities.online("device-1")).thenReturn(true);
        when(capabilities.actions("device-1")).thenReturn(List.of(
                action("system.brightness.set", true, false), action("business.reset", true, false),
                action("device.schema.get", true, false), action("unknown.raw", true, false),
                action("system.volume.set", false, true)));

        DebugOperations.AvailableRequests result = service.availableRequests("device-1");

        assertThat(result.requests()).extracting(DebugOperationCatalog.Operation::name)
                .containsExactly("debug.brightness.set", "debug.storage.format");
        JsonNode json = new ObjectMapper().valueToTree(result);
        assertThat(json.has("deviceId")).isTrue();
        assertThat(json.has("bindingOnly")).isFalse();
    }

    @Test
    void executionRejectsRawNamesAndUnsupportedOperationsBeforeDispatch() {
        var dispatcher = mock(PlatformRequestDispatcher.class);
        // Use the real application gate body, rather than stubbing the service result.
        org.mockito.Mockito.doAnswer(invocation ->
                ((java.util.function.Supplier<?>) invocation.getArgument(1)).get())
                .when(dispatcher).onDevice(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
        var gated = new DebugManagementService(dispatcher, mock(DebugStorageService.class), capabilities, displaySessions,
                mock(DisplayCommandService.class), sectionViews, mock(PrimaryViewPublisher.class), ownership,
                mock(DebugRequestJournal.class), businessConfigs, audioStreams, mock(PlatformRequestService.class),
                mock(com.zwbd.agentnexus.sdui.v2.transport.DeviceSender.class),
                mock(com.zwbd.agentnexus.sdui.v2.transport.SduiV2MessageRouter.class), providers, recordings, ownedDevices);
        when(capabilities.actions("device-1")).thenReturn(List.of(action("business.reset", true, false)));
        for (String name : List.of("business.reset", "device.schema.get", "system.brightness.set", "debug.brightness.set")) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    gated.request("device-1", new DebugRequest(name, java.util.Map.of("value", 50))))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        org.mockito.Mockito.verify(dispatcher, org.mockito.Mockito.never()).dispatchOperation(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        when(capabilities.actions("device-1")).thenReturn(List.of(action("system.brightness.set", true, false)));
        when(dispatcher.dispatchOperation(org.mockito.ArgumentMatchers.eq("device-1"),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(java.util.Map.of("value", 50))))
                .thenReturn(new PlatformRequestDispatcher.Result("request", "debug.brightness.set", true, null,
                        true, true, java.util.Map.of()));
        assertThat(gated.request("device-1", new DebugRequest("debug.brightness.set", java.util.Map.of("value", 50))).name())
                .isEqualTo("debug.brightness.set");
    }

    @Test
    void viewStateUsesTypedSpecsAndPreservesNullSnapshotFields() {
        when(displaySessions.snapshot("device-1")).thenReturn(new DisplaySessionService.DeviceDisplayState());
        when(displaySessions.imageSpec("device-1")).thenReturn(Optional.empty());
        when(displaySessions.canvasSpec("device-1")).thenReturn(Optional.empty());
        when(sectionViews.snapshot("device-1")).thenReturn(Optional.empty());
        when(ownership.find("device-1")).thenReturn(Optional.empty());
        when(capabilities.online("device-1")).thenReturn(false);

        DebugOperations.ViewState result = service.viewState("device-1");

        assertThat(result.deviceId()).isEqualTo("device-1");
        assertThat(result.online()).isFalse();
        JsonNode json = new ObjectMapper().valueToTree(result);
        assertThat(json.has("imageSpec")).isFalse();
        assertThat(json.has("canvasSpec")).isFalse();
        assertThat(json.has("primaryView")).isTrue();
        assertThat(json.get("primaryView").isNull()).isTrue();
        assertThat(json.has("screenOwnership")).isTrue();
    }

    @Test
    void businessStatusUsesTheCompleteDeviceProjection() {
        var config = new com.zwbd.agentnexus.sdui.v2.business.BusinessConfig("device-1", 0, List.of(
                com.zwbd.agentnexus.sdui.v2.business.BusinessScene.empty("lighting"),
                com.zwbd.agentnexus.sdui.v2.business.BusinessScene.empty("dashboard")));
        when(businessConfigs.effectiveDeviceState("device-1")).thenReturn(Optional.of(
                new BusinessConfigService.EffectiveDeviceState(config, "lighting-deployment", 2, null, false)));
        var status = service.businessConfigStatus("device-1");
        assertThat(status.primaryInstanceId()).isEqualTo("lighting-deployment");
        assertThat(status.instanceCount()).isEqualTo(2);
        assertThat(status.sceneCount()).isEqualTo(2);
        assertThat(status.sceneIds()).containsExactly("lighting", "dashboard");
        assertThat(status.confirmedByDevice()).isFalse();
    }

    @Test
    void transportDiagnosticsAreScopedToTheRequestedDevice() {
        var platformRequests = org.mockito.Mockito.mock(PlatformRequestService.class);
        var deviceSender = org.mockito.Mockito.mock(com.zwbd.agentnexus.sdui.v2.transport.DeviceSender.class);
        var router = org.mockito.Mockito.mock(com.zwbd.agentnexus.sdui.v2.transport.SduiV2MessageRouter.class);
        when(capabilities.online("device-1")).thenReturn(true);
        when(platformRequests.pendingCount("device-1")).thenReturn(2);
        when(deviceSender.inFlight("device-1")).thenReturn(1);
        when(router.rejectedEnvelopes("device-1")).thenReturn(3L);
        when(router.droppedBinaryFrames("device-1")).thenReturn(4L);
        when(deviceSender.droppedCanvasFrames("device-1")).thenReturn(5L);
        service = new DebugManagementService(mock(PlatformRequestDispatcher.class), mock(DebugStorageService.class), capabilities,
                displaySessions, mock(DisplayCommandService.class), sectionViews,
                mock(PrimaryViewPublisher.class), ownership, mock(DebugRequestJournal.class),
                mock(BusinessConfigService.class), audioStreams, platformRequests, deviceSender, router,
                providers, recordings, ownedDevices);

        DebugOperations.TransportDiagnostics result = service.transportDiagnostics("device-1");

        assertThat(result).isEqualTo(new DebugOperations.TransportDiagnostics(
                "device-1", "current_connection", true, 2, 1, 3L, 4L, 5L));
    }

    @Test
    void audioDiagnosticsExposeTheLastTerminalStateAndReason() {
        when(capabilities.online("device-1")).thenReturn(true);
        var stream = new AudioStreamService.StreamState(AudioStreamService.Direction.UPLINK,
                AudioStreamService.State.ABNORMAL, 100L, 250L, 4096L, "buffer_full");
        when(audioStreams.stateOf("device-1")).thenReturn(Optional.of(stream));

        DebugOperations.AudioDiagnostics result = service.audioDiagnostics("device-1");

        assertThat(result.deviceId()).isEqualTo("device-1");
        assertThat(result.stateWindow()).isEqualTo("current_connection");
        assertThat(result.online()).isTrue();
        assertThat(result.stream()).isEqualTo(stream);
        JsonNode json = new ObjectMapper().valueToTree(result);
        assertThat(json.at("/stream/endReason").asText()).isEqualTo("buffer_full");
        assertThat(json.at("/stream/bytesReceived").asLong()).isEqualTo(4096L);
    }

    private static CapabilityManagementQuery.ActionProjection action(String name,
                                                                       boolean usableInRequest,
                                                                       boolean usableInBinding) {
        return new CapabilityManagementQuery.ActionProjection(name, List.of("local"), usableInBinding,
                usableInRequest, List.of(), null, List.of());
    }
    @Test
    void recordingResultContainsAudioArtifactAndRecognizedText() {
        var audio = new com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts.AudioPayload(
                new byte[]{1, 2}, 22050, 1, 16);
        when(recordings.takeCompleted("device-1")).thenReturn(Optional.of(
                new com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts.CapturedAudio(audio, "artifact-1")));
        var stt = mock(com.zwbd.agentnexus.sdui.orchestration.contract.SttProvider.class);
        when(providers.stt()).thenReturn(Optional.of(stt));
        when(stt.transcribe(audio.pcm(), "pcm")).thenReturn("识别结果");
        var result = service.finishRecording("device-1");
        assertThat(result.artifactId()).isEqualTo("artifact-1");
        assertThat(result.text()).isEqualTo("识别结果");
        assertThat(result.bytes()).isEqualTo(2);
        assertThat(result.error()).isNull();
    }

    @Test
    void recordingResultKeepsAudioArtifactWhenRecognitionFails() {
        var audio = new com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts.AudioPayload(
                new byte[]{1, 2}, 22050, 1, 16);
        when(recordings.takeCompleted("device-1")).thenReturn(Optional.of(
                new com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts.CapturedAudio(audio, "artifact-1")));
        when(providers.stt()).thenReturn(Optional.empty());
        var result = service.finishRecording("device-1");
        assertThat(result.artifactId()).isEqualTo("artifact-1");
        assertThat(result.text()).isNull();
        assertThat(result.transcriptionError()).isNotBlank();
        assertThat(result.error()).isNull();
    }
}
