package com.zwbd.agentnexus.sdui.v2.business;

import com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService;
import com.zwbd.agentnexus.sdui.v2.display.DisplayCommandService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BusinessCleanupCoordinatorTest {

    @Test
    void resetLifecyclePausesCanvasThenRestoresOnFailureOrClearsOnSuccess() {
        DisplayCommandService display = mock(DisplayCommandService.class);
        AudioStreamService audio = mock(AudioStreamService.class);
        when(audio.clearAll("device-1")).thenReturn(List.of());
        BusinessCleanupCoordinator coordinator = new BusinessCleanupCoordinator(display, audio);

        coordinator.onBusinessResetRequested(new BusinessResetRequestedEvent("device-1"));
        coordinator.onBusinessResetFailed(new BusinessResetFailedEvent("device-1"));
        coordinator.onBusinessResetRequested(new BusinessResetRequestedEvent("device-1"));
        coordinator.onBusinessCleared(new BusinessClearedEvent(
                "device-1", BusinessClearedEvent.Reason.RESET_REQUESTED));

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(display);
        order.verify(display).pauseCanvasForBusinessReset("device-1");
        order.verify(display).resumeCanvasAfterFailedBusinessReset("device-1");
        order.verify(display).pauseCanvasForBusinessReset("device-1");
        order.verify(display).clear("device-1");
        verify(audio).clearAll("device-1");
    }
}
