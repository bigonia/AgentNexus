package com.zwbd.agentnexus.sdui.orchestration.runtime;

import com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts;
import com.zwbd.agentnexus.sdui.orchestration.contract.ProviderRegistry;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueReference;
import com.zwbd.agentnexus.sdui.orchestration.plan.PlanStep;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;
import java.util.List;
import java.io.ByteArrayOutputStream;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlatformStepExecutorTest {

    @Test
    void uiShowOverridesStaticFieldsWithLiteralTextAndResolvedReferences() {
        FlowRuntimePorts.DeviceCommands commands = mock(FlowRuntimePorts.DeviceCommands.class);
        FlowRuntimePorts.ViewState viewState = mock(FlowRuntimePorts.ViewState.class);
        when(commands.isOnline("device-1")).thenReturn(true);
        when(commands.showSection(eq("device-1"), any(), eq("scene-1")))
                .thenReturn(CompletableFuture.completedFuture(new FlowRuntimePorts.CommandResult(true, null)));
        PlatformStepExecutor executor = new PlatformStepExecutor(commands, viewState,
                mock(ProviderRegistry.class), mock(FlowRuntimePorts.RecordedAudio.class), org.mockito.Mockito.mock(com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialPlayer.class));
        InvocationScope scope = new InvocationScope("inv-show");
        scope.put("show.value", "资源正文");
        FlowStep source = new FlowStep(DeviceRole.LOCAL, "ui.show", Map.of(), Map.of(), "home",
                Map.of("title", ValueArgument.of("新的标题"), "text", ValueArgument.of("@show.value")));
        var ui = new com.zwbd.agentnexus.sdui.orchestration.model.UiResource("home", DeviceRole.LOCAL,
                "text_section", Map.of("title", "旧标题", "text", "旧正文"));
        var result = executor.execute("device-1", PlanStep.platform(source, "show", 0, "show"),
                scope, ui, "scene-1");
        assertTrue(result.ok());
        Map<String, Object> expected = Map.of("sectionId", "home", "sectionType", "text_section",
                "fields", Map.of("title", "新的标题", "text", "资源正文"));
        verify(commands).showSection("device-1", expected, "scene-1");
        verify(viewState).remember("device-1", expected, "scene-1");
    }

    @Test
    void continuesWithCapabilityGatedDeviceRequestAndResolvedParameters() {
        FlowRuntimePorts.DeviceCommands commands = mock(FlowRuntimePorts.DeviceCommands.class);
        when(commands.requestTimeoutMs()).thenReturn(1000L);
        when(commands.requestAction("device-1", "system.volume.set", Map.of("value", 42)))
                .thenReturn(CompletableFuture.completedFuture(new FlowRuntimePorts.CommandResult(true, null)));
        PlatformStepExecutor executor = new PlatformStepExecutor(commands,
                mock(FlowRuntimePorts.ViewState.class), mock(ProviderRegistry.class),
                mock(FlowRuntimePorts.RecordedAudio.class), org.mockito.Mockito.mock(com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialPlayer.class));
        InvocationScope scope = new InvocationScope("inv-1");
        scope.put("volume", 42);
        FlowStep step = new FlowStep(DeviceRole.LOCAL, "system.volume.set",
                Map.of("value", ValueArgument.Reference.of(ValueReference.of("volume"))),
                Map.of(), null, Map.of());

        PlatformStepExecutor.StepExecution result = executor.execute("device-1",
                PlanStep.platform(step, "flow-1", 2, "after callback"), scope, null, null);

        assertTrue(result.ok());
        assertEquals("system.volume.set", result.action());
        verify(commands).requestAction("device-1", "system.volume.set", Map.of("value", 42));
    }

    @Test
    void failsMissingRuntimeReferenceWithoutSendingDeviceRequest() {
        FlowRuntimePorts.DeviceCommands commands = mock(FlowRuntimePorts.DeviceCommands.class);
        PlatformStepExecutor executor = new PlatformStepExecutor(commands,
                mock(FlowRuntimePorts.ViewState.class), mock(ProviderRegistry.class),
                mock(FlowRuntimePorts.RecordedAudio.class), org.mockito.Mockito.mock(com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialPlayer.class));
        FlowStep step = new FlowStep(DeviceRole.LOCAL, "system.volume.set",
                Map.of("value", ValueArgument.Reference.of(ValueReference.of("missing"))),
                Map.of(), null, Map.of());

        PlatformStepExecutor.StepExecution result = executor.execute("device-1",
                PlanStep.platform(step, "flow-1", 2, "after callback"), new InvocationScope("inv-2"), null, null);

        assertTrue(!result.ok());
        assertTrue(result.error().contains("@missing"));
        verify(commands, never()).requestAction("device-1", "system.volume.set", Map.of());
    }

    @Test
    void recordsAudioAsOneBusinessStepAndPublishesItsOutput() {
        FlowRuntimePorts.DeviceCommands commands = mock(FlowRuntimePorts.DeviceCommands.class);
        FlowRuntimePorts.RecordedAudio recordings = mock(FlowRuntimePorts.RecordedAudio.class);
        when(commands.isOnline("device-1")).thenReturn(true);
        when(commands.requestTimeoutMs()).thenReturn(1000L);
        when(commands.requestAction("device-1", "audio.capture.start", Map.of()))
                .thenReturn(CompletableFuture.completedFuture(new FlowRuntimePorts.CommandResult(true, null)));
        when(commands.requestAction("device-1", "audio.capture.stop", Map.of()))
                .thenReturn(CompletableFuture.completedFuture(new FlowRuntimePorts.CommandResult(true, null)));
        var payload = new FlowRuntimePorts.AudioPayload(new byte[]{1, 2, 3, 4}, 22050, 1, 16);
        when(recordings.takeCompleted(eq("device-1"), any(String.class))).thenReturn(Optional.empty(),
                Optional.of(new FlowRuntimePorts.CapturedAudio(payload, "artifact-1")));
        PlatformStepExecutor executor = new PlatformStepExecutor(commands,
                mock(FlowRuntimePorts.ViewState.class), mock(ProviderRegistry.class), recordings, org.mockito.Mockito.mock(com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialPlayer.class));
        InvocationScope scope = new InvocationScope("inv-record");
        FlowStep step = new FlowStep(DeviceRole.LOCAL, "audio.record",
                Map.of("duration_ms", ValueArgument.of(1), "mode", ValueArgument.of("timed")),
                Map.of("result", ValueReference.of("capture.result")), null, Map.of());

        PlatformStepExecutor.StepExecution result = executor.execute("device-1",
                PlanStep.platform(step, "capture", 0, "recording recipe"), scope, null, null);

        assertTrue(result.ok());
        assertEquals(payload, ((RecordingProduct) scope.get("capture.result").orElseThrow()).audio());
        verify(commands).requestAction("device-1", "audio.capture.start", Map.of());
        verify(commands).requestAction("device-1", "audio.capture.stop", Map.of());
    }



    @Test
    void playsCanvasFramesInsideOneOpenCloseSession() throws Exception {
        FlowRuntimePorts.DeviceCommands commands = mock(FlowRuntimePorts.DeviceCommands.class);
        when(commands.isOnline("device-1")).thenReturn(true);
        when(commands.requestTimeoutMs()).thenReturn(1000L);
        when(commands.openCanvas(eq("device-1"), eq(128), eq(128), any(int[].class), eq(30), eq("scene-1")))
                .thenReturn(CompletableFuture.completedFuture(new FlowRuntimePorts.CommandResult(true, null)));
        when(commands.sendCanvasFrame(eq("device-1"), any(byte[].class))).thenReturn(true);
        when(commands.closeCanvas("device-1"))
                .thenReturn(CompletableFuture.completedFuture(new FlowRuntimePorts.CommandResult(true, null)));
        BufferedImage source = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(source, "png", png);
        InvocationScope scope = new InvocationScope("canvas-invocation");
        scope.put("animation.frames", List.of(png.toByteArray(), png.toByteArray()));
        FlowStep step = new FlowStep(DeviceRole.LOCAL, "canvas.play",
                Map.of("frames", ValueArgument.Reference.of(ValueReference.of("animation.frames")),
                        "fps", ValueArgument.of(30)), Map.of(), null, Map.of());
        PlatformStepExecutor executor = new PlatformStepExecutor(commands,
                mock(FlowRuntimePorts.ViewState.class), mock(ProviderRegistry.class),
                mock(FlowRuntimePorts.RecordedAudio.class), org.mockito.Mockito.mock(com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialPlayer.class));

        var result = executor.execute("device-1", PlanStep.platform(step, "animation", 0, "canvas recipe"),
                scope, null, "scene-1");

        assertTrue(result.ok());
        var order = org.mockito.Mockito.inOrder(commands);
        order.verify(commands).openCanvas(eq("device-1"), eq(128), eq(128), any(int[].class), eq(30), eq("scene-1"));
        order.verify(commands, org.mockito.Mockito.times(2))
                .sendCanvasFrame(eq("device-1"), any(byte[].class));
        order.verify(commands).closeCanvas("device-1");
    }
    @Test
    void toggleProducesOneProductOnlyAfterStopAndRejectsOtherOwners() {
        var commands = mock(FlowRuntimePorts.DeviceCommands.class);
        var recordings = mock(FlowRuntimePorts.RecordedAudio.class);
        var providers = mock(ProviderRegistry.class);
        var stt = mock(com.zwbd.agentnexus.sdui.orchestration.contract.SttProvider.class);
        when(providers.stt()).thenReturn(Optional.of(stt));
        when(commands.isOnline("device-1")).thenReturn(true);
        when(commands.requestTimeoutMs()).thenReturn(1000L);
        when(commands.requestAction(eq("device-1"), any(), eq(Map.of())))
                .thenReturn(CompletableFuture.completedFuture(new FlowRuntimePorts.CommandResult(true, null)));
        var audio = new FlowRuntimePorts.AudioPayload(new byte[]{1, 2}, 22050, 1, 16);
        when(recordings.takeCompleted(eq("device-1"), any(String.class))).thenReturn(Optional.empty(),
                Optional.of(new FlowRuntimePorts.CapturedAudio(audio, "recording-1")));
        when(stt.transcribe(audio.pcm(), "pcm")).thenReturn("你好");
        var executor = new PlatformStepExecutor(commands, mock(FlowRuntimePorts.ViewState.class), providers, recordings, org.mockito.Mockito.mock(com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialPlayer.class));
        var source = new FlowStep(DeviceRole.LOCAL, "audio.record", Map.of("mode", ValueArgument.of("toggle")),
                Map.of("result", ValueReference.of("capture.result")), null, Map.of());
        var step = PlanStep.platform(source, "capture", 0, "toggle");
        var scope = new InvocationScope("same-invocation");

        var started = executor.execute("device-1", step, scope, null, null);
        assertEquals(true, started.detail().get("awaitingStop"));
        assertEquals(0, scope.size());
        assertTrue(!executor.execute("device-1", step, new InvocationScope("other"), null, null).ok());
        var stopped = executor.execute("device-1", step, scope, null, null);
        assertTrue(stopped.ok());
        assertEquals(audio, ((RecordingProduct) scope.get("capture.result").orElseThrow()).audio());
        verify(providers, never()).stt();
        verify(commands).requestAction("device-1", "audio.capture.start", Map.of());
        verify(commands).requestAction("device-1", "audio.capture.stop", Map.of());
    }

    @Test
    void preservesAudioWhenTranscriptionFails() {
        var commands = mock(FlowRuntimePorts.DeviceCommands.class);
        var recordings = mock(FlowRuntimePorts.RecordedAudio.class);
        var providers = mock(ProviderRegistry.class);
        when(providers.stt()).thenReturn(Optional.empty());
        when(commands.isOnline("device-1")).thenReturn(true);
        when(commands.requestTimeoutMs()).thenReturn(1000L);
        when(commands.requestAction(eq("device-1"), any(), eq(Map.of())))
                .thenReturn(CompletableFuture.completedFuture(new FlowRuntimePorts.CommandResult(true, null)));
        var audio = new FlowRuntimePorts.AudioPayload(new byte[]{1, 2}, 22050, 1, 16);
        when(recordings.takeCompleted(eq("device-1"), any(String.class))).thenReturn(Optional.empty(),
                Optional.of(new FlowRuntimePorts.CapturedAudio(audio, "recording-1")));
        var executor = new PlatformStepExecutor(commands, mock(FlowRuntimePorts.ViewState.class), providers, recordings, org.mockito.Mockito.mock(com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialPlayer.class));
        var source = new FlowStep(DeviceRole.LOCAL, "audio.record", Map.of("mode", ValueArgument.of("toggle")),
                Map.of("result", ValueReference.of("capture.result")), null, Map.of());
        var step = PlanStep.platform(source, "capture", 0, "toggle");
        var scope = new InvocationScope("same-invocation");
        executor.execute("device-1", step, scope, null, null);
        var result = executor.execute("device-1", step, scope, null, null);
        assertTrue(result.ok());
        assertTrue(scope.has("capture.result"));
        var ui = new com.zwbd.agentnexus.sdui.orchestration.model.UiResource("home", DeviceRole.LOCAL,
                "text_section", Map.of());
        var show = new FlowStep(DeviceRole.LOCAL, "ui.show", Map.of(), Map.of(), "home",
                Map.of("text", ValueArgument.of("@capture.result")));
        var failedText = executor.execute("device-1", PlanStep.platform(show, "capture", 1, ""), scope, ui, "home");
        assertTrue(!failedText.ok());
        assertEquals(audio, ((RecordingProduct) scope.get("capture.result").orElseThrow()).audio());
    }

    @Test
    void refusesAmbiguousPlaybackInputBeforeSending() {
        var commands = mock(FlowRuntimePorts.DeviceCommands.class);
        when(commands.isOnline("device-1")).thenReturn(true);
        var executor = new PlatformStepExecutor(commands, mock(FlowRuntimePorts.ViewState.class),
                mock(ProviderRegistry.class), mock(FlowRuntimePorts.RecordedAudio.class), org.mockito.Mockito.mock(com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialPlayer.class));
        var source = new FlowStep(DeviceRole.LOCAL, "audio.play",
                Map.of("text", ValueArgument.of("hello"), "tone", ValueArgument.of("short")), Map.of(), null, Map.of());
        var result = executor.execute("device-1", PlanStep.platform(source, "flow", 0, "audio"),
                new InvocationScope(), null, null);
        assertTrue(!result.ok());
        verify(commands, never()).startAudio(any(), org.mockito.ArgumentMatchers.anyInt(),
                org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt());
    }
    @Test
    void sameProductProvidesCachedTextToUiAndOriginalAudioToPlayback() {
        var commands = mock(FlowRuntimePorts.DeviceCommands.class);
        var providers = mock(ProviderRegistry.class);
        var stt = mock(com.zwbd.agentnexus.sdui.orchestration.contract.SttProvider.class);
        var payload = new FlowRuntimePorts.AudioPayload(new byte[]{1, 2, 3, 4}, 22050, 1, 16);
        when(providers.stt()).thenReturn(Optional.of(stt));
        when(stt.transcribe(payload.pcm(), "pcm")).thenReturn("原声对应的文字");
        when(commands.isOnline("B")).thenReturn(true);
        when(commands.showSection(eq("B"), any(), eq("page")))
                .thenReturn(CompletableFuture.completedFuture(new FlowRuntimePorts.CommandResult(true, null)));
        when(commands.startAudio("B", 22050, 1, 16))
                .thenReturn(CompletableFuture.completedFuture(new FlowRuntimePorts.CommandResult(true, null)));
        when(commands.stopAudio(eq("B"), any()))
                .thenReturn(CompletableFuture.completedFuture(new FlowRuntimePorts.CommandResult(true, null)));
        when(commands.maxBinaryFrameBytes()).thenReturn(1024);
        when(commands.sendAudio(eq("B"), any(), any())).thenReturn(true);
        var executor = new PlatformStepExecutor(commands, mock(FlowRuntimePorts.ViewState.class), providers,
                mock(FlowRuntimePorts.RecordedAudio.class), org.mockito.Mockito.mock(com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialPlayer.class));
        var scope = new InvocationScope("call");
        scope.put("recording", new RecordingProduct(payload));
        var play = new FlowStep(DeviceRole.TARGET, "audio.play", Map.of("source", ValueArgument.of("@recording")),
                Map.of(), null, Map.of());
        assertTrue(executor.execute("B", PlanStep.platform(play, "talk", 1, ""), scope, null, null).ok());
        verify(providers, never()).stt();
        verify(providers, never()).tts();
        var ui = new com.zwbd.agentnexus.sdui.orchestration.model.UiResource("page", DeviceRole.LOCAL,
                "text_section", Map.of());
        var show = new FlowStep(DeviceRole.LOCAL, "ui.show", Map.of(), Map.of(), "page",
                Map.of("text", ValueArgument.of("@recording")));
        assertTrue(executor.execute("B", PlanStep.platform(show, "talk", 2, ""), scope, ui, "page").ok());
        assertTrue(executor.execute("B", PlanStep.platform(show, "talk", 3, ""), scope, ui, "page").ok());
        verify(stt).transcribe(payload.pcm(), "pcm");
        verify(commands, org.mockito.Mockito.times(2)).showSection("B", Map.of("sectionId", "page",
                "sectionType", "text_section", "fields", Map.of("text", "原声对应的文字")), "page");
        assertEquals(payload, ((RecordingProduct) scope.get("recording").orElseThrow()).audio());
    }

}
