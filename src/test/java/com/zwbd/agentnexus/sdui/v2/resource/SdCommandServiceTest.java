package com.zwbd.agentnexus.sdui.v2.resource;

import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceSender;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SdCommandServiceTest {
    @Test
    void doesNotDispatchOnAConnectionDifferentFromTheVerifiedInventory() {
        var requests = mock(PlatformRequestService.class);
        var awaiter = mock(SdEventAwaiter.class);
        var capabilities = mock(CapabilityRegistryV2.class);
        var request = mock(PlatformRequestService.PreparedRequest.class);
        when(capabilities.schemaFor("device")).thenReturn(Optional.of(new CapabilitySchemaV2("3", "1", "board", List.of(),
                List.of(new CapabilitySchemaV2.ActionSpec("audio.resource.play", List.of(), List.of("request"))),
                null, List.of("audio.resource.state"))));
        when(requests.prepare(eq("device"), anyString(), any(), anyLong())).thenReturn(request);
        when(request.connectionGeneration()).thenReturn(2L);
        var service = new SdCommandService(requests, awaiter, mock(DeviceSender.class), capabilities);
        assertThat(service.execute("device", "audio.resource.play", Map.of("sha256", "hash"),
                "audio.resource.state", "hash", 10000, 1L).join().resultOk()).isFalse();
        assertThat(service.executeAccepted("device", "audio.resource.play", Map.of("sha256", "hash"),
                "audio.resource.state", "hash", 10000, 1L).join().accepted()).isFalse();
        verify(request, never()).dispatch();
        verifyNoInteractions(awaiter);
    }
}
