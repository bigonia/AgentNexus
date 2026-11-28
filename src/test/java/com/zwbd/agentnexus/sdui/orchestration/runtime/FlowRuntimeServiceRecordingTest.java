package com.zwbd.agentnexus.sdui.orchestration.runtime;

import com.zwbd.agentnexus.sdui.orchestration.contract.*;
import com.zwbd.agentnexus.sdui.orchestration.deploy.*;
import com.zwbd.agentnexus.sdui.orchestration.model.*;
import com.zwbd.agentnexus.sdui.orchestration.plan.*;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerCatalog;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FlowRuntimeServiceRecordingTest {
    @Test
    void suspendedCaptureEndsCurrentOperationAndLaterToggleStartsAnotherRunUsingSameSession() {
        var executor = mock(PlatformStepExecutor.class);
        var runs = mock(BusinessRunStore.class);
        var plan = new FrozenScenePlan(TriggerCatalog.ofFrozen("biz", List.of(), null), List.of(),
                List.of(PlanStep.platform(new FlowStep(DeviceRole.LOCAL, "audio.record", Map.of(),
                        Map.of(), null, Map.of()), "capture", 0, "record")), List.of());
        var deployment = new DeploymentSnapshot("deployment", "biz", "active", new DeviceBindings("device", List.of()),
                Map.of(), Map.of("device", plan), Map.of(), LocalDateTime.now(), null);
        var service = new FlowRuntimeService(mock(FlowRuntimePorts.RecordedAudio.class),
                mock(InteractionTokenPort.class), mock(BusinessDeploymentStore.class), runs, executor,
                mock(ScreenOwnership.class), mock(ExternalInvocationRegistry.class),
                mock(PrimaryViewPublisher.class), mock(FlowRuntimePorts.DeviceWork.class));
        var started = new BusinessRunStore.Run("start-run", "biz", "deployment", "device", "capture", "button",
                "start-invocation", "running", null, null, null, List.of(), LocalDateTime.now(), null);
        var stopped = new BusinessRunStore.Run("stop-run", "biz", "deployment", "device", "capture", "button",
                "stop-invocation", "running", null, null, null, List.of(), LocalDateTime.now(), null);
        when(runs.begin(anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(started, stopped);
        when(executor.execute(eq("device"), any(), any(), any(), any(), any()))
                .thenReturn(PlatformStepExecutor.StepExecution.ok("audio.record", Map.of("awaitingStop", true,
                        "captureId", "capture-1", "startedAtMillis", System.currentTimeMillis())),
                        PlatformStepExecutor.StepExecution.ok("audio.record", Map.of("artifactId", "audio-1")));
        var token = new InteractionTokenPort.TokenContext("device", "button", "deployment", "capture");
        var context = new FlowRuntimeService.FlowContext("device", deployment, "capture", token, Map.of(), null, null);

        assertThat(service.continueFlow(context).status()).isEqualTo(BusinessRunStore.STATUS_PASSED);
        verify(runs).suspend(eq("start-run"), eq("device"), eq(0), anyLong(), anyList());
        verify(executor, never()).cancelRecording(anyString(), anyString());
        assertThat(service.continueFlow(context).status()).isEqualTo(BusinessRunStore.STATUS_PASSED);
        verify(runs).clearContinuation("start-run", "device");
        verify(runs).complete(eq("stop-run"), eq("device"), eq("passed"), isNull(), isNull(), isNull(), anyList());
        var scopes = org.mockito.ArgumentCaptor.forClass(InvocationScope.class);
        verify(executor, times(2)).execute(eq("device"), any(), scopes.capture(), any(), any(), any());
        assertThat(scopes.getAllValues().get(1)).isSameAs(scopes.getAllValues().get(0));
    }
    @Test
    void debugReplacementClearsSuspendedCaptureWithoutContinuingItsSuccessPath() {
        var executor = mock(PlatformStepExecutor.class);
        var runs = mock(BusinessRunStore.class);
        var plan = new FrozenScenePlan(TriggerCatalog.ofFrozen("biz", List.of(), null), List.of(),
                List.of(PlanStep.platform(new FlowStep(DeviceRole.LOCAL, "audio.record", Map.of(),
                        Map.of(), null, Map.of()), "capture", 0, "record")), List.of());
        var deployment = new DeploymentSnapshot("deployment", "biz", "active", new DeviceBindings("device", List.of()),
                Map.of(), Map.of("device", plan), Map.of(), LocalDateTime.now(), null);
        var service = new FlowRuntimeService(mock(FlowRuntimePorts.RecordedAudio.class),
                mock(InteractionTokenPort.class), mock(BusinessDeploymentStore.class), runs, executor,
                mock(ScreenOwnership.class), mock(ExternalInvocationRegistry.class),
                mock(PrimaryViewPublisher.class), mock(FlowRuntimePorts.DeviceWork.class));
        var started = new BusinessRunStore.Run("start-run", "biz", "deployment", "device", "capture", "button",
                "start-invocation", "running", null, null, null, List.of(), LocalDateTime.now(), null);
        var stopped = new BusinessRunStore.Run("stop-run", "biz", "deployment", "device", "capture", "button",
                "stop-invocation", "running", null, null, null, List.of(), LocalDateTime.now(), null);
        when(runs.begin(anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(started, stopped);
        when(executor.execute(eq("device"), any(), any(), any(), any(), any()))
                .thenReturn(PlatformStepExecutor.StepExecution.ok("audio.record", Map.of("awaitingStop", true,
                        "captureId", "capture-1", "startedAtMillis", System.currentTimeMillis())),
                        PlatformStepExecutor.StepExecution.ok("audio.record", Map.of("artifactId", "audio-1")));
        var token = new InteractionTokenPort.TokenContext("device", "button", "deployment", "capture");
        var context = new FlowRuntimeService.FlowContext("device", deployment, "capture", token, Map.of(), null, null);

        service.continueFlow(context);
        service.interruptDebugCapture("device");
        verify(executor).markDebugCaptureStopped("device");
        verify(executor).cancelRecording(eq("device"), anyString());
        verify(executor, times(1)).execute(eq("device"), any(), any(), any(), any(), any());
        verify(runs).complete(eq("start-run"), eq("device"), eq(BusinessRunStore.STATUS_FAILED),
                eq(0), eq("audio.record"), eq("采集被调试操作中断"), anyList());
    }

}
