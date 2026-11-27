package com.zwbd.agentnexus.sdui.scene;

import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.debug.PlatformRequestDispatcher;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import com.zwbd.agentnexus.sdui.v2.transport.RgbCommandControl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class HomeExecutionServiceTest {
    private final TerminalSceneService scenes = mock(TerminalSceneService.class);
    private final TerminalSceneRegistry registry = mock(TerminalSceneRegistry.class);
    private final PrimaryViewPublisher views = mock(PrimaryViewPublisher.class);
    private final PlatformRequestDispatcher dispatcher = mock(PlatformRequestDispatcher.class);
    private final RgbCommandControl rgb = mock(RgbCommandControl.class);
    private final CapabilityQueryService capabilities = mock(CapabilityQueryService.class);
    private final HomeExecutionService service = new HomeExecutionService(scenes, registry, views,
            mock(DeviceTaskExecutor.class), mock(DeviceTenantScope.class), dispatcher, rgb, capabilities);
    private final AtomicLong revision = new AtomicLong();
    private long started;

    @BeforeEach void home() {
        var foreground = new TerminalSceneRegistry.Foreground();
        foreground.scene = "home";
        started = System.currentTimeMillis();
        when(registry.foreground("device")).thenReturn(foreground);
        when(views.currentSceneId("device")).thenReturn(Optional.of("nexus-home"));
        when(registry.viewRevision("device")).thenAnswer(invocation -> revision.get());
        // Unit tests exercise the page state machine only; a terminal without the light action keeps light() inert.
        when(capabilities.actions("device")).thenReturn(List.of());
        when(scenes.presentation(eq("device"), any())).thenAnswer(invocation -> ((Supplier<?>)invocation.getArgument(1)).get());
        when(views.deliver(eq("device"), any(), eq("nexus-home"))).thenAnswer(invocation -> {
            revision.incrementAndGet(); return PlatformRequestService.Outcome.success();
        });
    }

    private Map<String, Object> report(String turn, long time, String state) {
        return service.report("device", new HomeExecutionService.Report("session", turn, time, state, null));
    }

    @Test void oldCompletionAndDuplicateStartCannotReplaceNewTurn() {
        report("old", started, "started");
        report("new", started + 1, "started");
        assertThat(report("old", started, "completed")).containsEntry("displayed", false);
        assertThat(report("new", started + 1, "started")).containsEntry("displayed", false);
        assertThat(report("new", started + 1, "completed")).containsEntry("displayed", true);
        verify(views, times(3)).deliver(eq("device"), any(), eq("nexus-home"));
    }

    @Test void completedTurnPreservesAnExplicitResultPage() {
        report("turn", started, "started");
        revision.incrementAndGet();
        assertThat(report("turn", started, "completed")).containsEntry("reason", "view_changed");
        verify(views, times(1)).deliver(eq("device"), any(), eq("nexus-home"));
    }

    @Test void leavingHomePreventsHookFromTakingOverAnApp() {
        report("turn", started, "started");
        when(views.currentSceneId("device")).thenReturn(Optional.of("app-rule"));
        assertThat(report("turn", started, "completed")).containsEntry("displayed", false);
        assertThat(report("next", started + 1, "started")).containsEntry("reason", "home_not_foreground");
        verify(views, times(1)).deliver(eq("device"), any(), eq("nexus-home"));
    }

    @Test void missingStartCannotTurnAnUnrelatedPageIntoSuccess() {
        assertThat(report("turn", started, "completed")).containsEntry("displayed", false);
        verify(views, never()).deliver(anyString(), any(), anyString());
    }
}
