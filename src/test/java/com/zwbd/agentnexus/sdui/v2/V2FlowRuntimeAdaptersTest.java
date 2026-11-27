package com.zwbd.agentnexus.sdui.v2;

import com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts;
import com.zwbd.agentnexus.sdui.v2.audio.AudioCommandService;
import com.zwbd.agentnexus.sdui.v2.audio.UplinkAudioCapture;
import com.zwbd.agentnexus.sdui.v2.audio.WavPcm;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import com.zwbd.agentnexus.sdui.v2.display.DisplayCommandService;
import com.zwbd.agentnexus.sdui.v2.display.SectionViewResolver;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class V2FlowRuntimeAdaptersTest {

    @Test
    void genericRuntimeRequestRequiresDeviceSchemaRequestCapability() {
        DisplayCommandService display = mock(DisplayCommandService.class);
        AudioCommandService audio = mock(AudioCommandService.class);
        DeviceConnectionRegistry connections = mock(DeviceConnectionRegistry.class);
        CapabilityQueryService capabilities = mock(CapabilityQueryService.class);
        PlatformRequestService requests = mock(PlatformRequestService.class);
        V2DeviceCommandAdapter adapter = new V2DeviceCommandAdapter(display, audio, connections,
                new V2ProtocolProperties(), capabilities, requests);
        CapabilitySchemaV2 schema = new CapabilitySchemaV2("v2", "1", null, List.of(),
                List.of(new CapabilitySchemaV2.ActionSpec("system.volume.set", List.of(), List.of("request"))),
                null);
        when(capabilities.schemaOf("device-1")).thenReturn(Optional.of(schema));
        when(requests.send("device-1", "system.volume.set", Map.of("value", 25)))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));

        var result = adapter.requestAction("device-1", "system.volume.set", Map.of("value", 25)).join();

        assertEquals(new FlowRuntimePorts.CommandResult(true, null), result);
        verify(requests).send("device-1", "system.volume.set", Map.of("value", 25));

        CapabilitySchemaV2 bindingOnly = new CapabilitySchemaV2("v2", "1", null, List.of(),
                List.of(new CapabilitySchemaV2.ActionSpec("feedback.rgb.off", List.of(), List.of("binding"))),
                null);
        when(capabilities.schemaOf("device-2")).thenReturn(Optional.of(bindingOnly));
        var rejected = adapter.requestAction("device-2", "feedback.rgb.off", Map.of()).join();
        assertEquals(new FlowRuntimePorts.CommandResult(false, "unsupported_action"), rejected);
        verify(requests, never()).send("device-2", "feedback.rgb.off", Map.of());
    }

    @Test
    void commandAdapterMapsSectionOutcomeAndUsesLiveConnectionState() {
        DisplayCommandService display = mock(DisplayCommandService.class);
        AudioCommandService audio = mock(AudioCommandService.class);
        DeviceConnectionRegistry connections = mock(DeviceConnectionRegistry.class);
        V2ProtocolProperties properties = new V2ProtocolProperties();
        V2DeviceCommandAdapter adapter = new V2DeviceCommandAdapter(display, audio, connections, properties,
                mock(CapabilityQueryService.class), mock(PlatformRequestService.class));
        Map<String, Object> section = Map.of("sectionId", "main");
        when(display.sendSection("device-1", section, "scene-1"))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        when(connections.isOnline("device-1")).thenReturn(true);

        var result = adapter.showSection("device-1", section, "scene-1").join();

        assertEquals(new FlowRuntimePorts.CommandResult(true, null), result);
        assertEquals(true, adapter.isOnline("device-1"));
        verify(display).sendSection("device-1", section, "scene-1");
    }

    @Test
    void viewStateAdapterOnlyUpdatesTheDisplaySnapshot() {
        SectionViewResolver resolver = mock(SectionViewResolver.class);
        V2ViewStateAdapter adapter = new V2ViewStateAdapter(resolver);
        Map<String, Object> section = Map.of("sectionId", "main");

        adapter.remember("device-1", section, "scene-1");

        verify(resolver).remember("device-1", section, "scene-1");
    }

    @Test
    void recordedAudioAdapterPreservesPayloadAndArtifactIdentity() {
        UplinkAudioCapture uplink = mock(UplinkAudioCapture.class);
        byte[] pcm = {1, 2, 3};
        when(uplink.takeCompleted("device-1")).thenReturn(Optional.of(new UplinkAudioCapture.CapturedAudio(
                new WavPcm.Payload(pcm, 22050, 1, 16, false), "artifact-1", 10, "stopped")));
        V2RecordedAudioAdapter adapter = new V2RecordedAudioAdapter(uplink);

        FlowRuntimePorts.CapturedAudio captured = adapter.takeCompleted("device-1").orElseThrow();

        assertEquals("artifact-1", captured.artifactId());
        assertArrayEquals(pcm, captured.payload().pcm());
        assertEquals(22050, captured.payload().sampleRate());
    }
}
