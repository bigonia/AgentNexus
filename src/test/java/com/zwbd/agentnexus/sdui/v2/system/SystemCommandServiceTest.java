package com.zwbd.agentnexus.sdui.v2.system;

import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SystemCommandServiceTest {

    private static final String DEVICE = "device-1";
    private PlatformRequestService requests;
    private SystemCommandService system;

    @BeforeEach
    void setUp() {
        requests = mock(PlatformRequestService.class);
        system = new SystemCommandService(requests);
    }

    @Test
    void rejectedVolumeDoesNotBecomeReconnectDesiredState() {
        when(requests.send(eq(DEVICE), eq("system.volume.set"), any()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("invalid_value")));

        system.setVolume(DEVICE, 30).join();

        assertEquals(null, system.desiredOf(DEVICE).volume());
    }

    @Test
    void acceptedVolumeAndBrightnessBecomeReconnectDesiredState() {
        when(requests.send(eq(DEVICE), eq("system.volume.set"), any()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        when(requests.send(eq(DEVICE), eq("system.brightness.set"), any()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));

        system.setVolume(DEVICE, 30).join();
        system.setBrightness(DEVICE, 70).join();

        assertEquals(new SystemCommandService.DesiredSystemState(30, 70), system.desiredOf(DEVICE));
    }
}
