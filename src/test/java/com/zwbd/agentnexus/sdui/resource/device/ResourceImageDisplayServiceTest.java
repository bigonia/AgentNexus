package com.zwbd.agentnexus.sdui.resource.device;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry;
import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.display.*;
import com.zwbd.agentnexus.sdui.v2.resource.SdCommandService;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceSender;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ResourceImageDisplayServiceTest {
    @Test
    void displayedImageKeepsSceneAndCanBeReactivatedWithoutOnlineImageTransfer() throws Exception {
        String hash = "a".repeat(64);
        var resources = mock(DeviceResourceService.class);
        var commands = mock(SdCommandService.class);
        var scenes = mock(TerminalSceneRegistry.class);
        var sessions = new DisplaySessionService();
        var connections = mock(DeviceConnectionRegistry.class);
        var sender = mock(DeviceSender.class);
        var service = new ResourceImageDisplayService(resources, commands, scenes, sessions, sender, mock(com.zwbd.agentnexus.sdui.v2.display.NetworkImageService.class), connections,
                mock(com.zwbd.agentnexus.sdui.v2.display.SectionViewResolver.class),
                mock(com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope.class));
        when(connections.currentGeneration("device")).thenReturn(1L);
        when(connections.isCurrent("device", 1)).thenReturn(true);
        when(scenes.allowsView(eq("device"), any())).thenReturn(true);
        when(resources.snapshot("device")).thenReturn(new DeviceResourceService.DeviceResourcesView("device", true,
                true, "ready", 100000L, 50000L, Map.of(), 1L, null, true, null, true, null, 1,
                List.of(new DeviceResourceService.ObservedResourceView(hash, "png", 1000, true, "image", "图片",
                        null, List.of(), Map.of(), false))));
        when(commands.execute(eq("device"), eq("display.resource.show"), any(), eq("display.resource.state"),
                eq(hash), anyLong(), eq(1L))).thenReturn(CompletableFuture.completedFuture(
                        new SdCommandService.CommandOutcome("request", 1, true, null,
                                new ObjectMapper().readTree("{\"state\":\"displayed\",\"source\":\"sd_resource\",\"origin_request_id\":\"request\"}"))));
        var image = new DisplaySessionService.ResourceImageSnapshot(hash, 1000);
        assertThat(service.show("device", image, "scene-one").join().ok()).isTrue();
        assertThat(sessions.resourceImageSnapshot("device")).contains(image);
        verify(scenes).viewAccepted("device", "scene-one");
        verify(commands).execute(eq("device"), eq("display.resource.show"), eq(Map.of("sha256", hash, "scene_id", "scene-one")),
                anyString(), eq(hash), anyLong(), eq(1L));
        var publisher = new PrimaryViewPublisher(mock(DisplayCommandService.class), sessions,
                mock(SectionViewResolver.class), new V2ProtocolProperties(), service);
        assertThat(publisher.reactivateScene("device", "scene-two").join().ok()).isTrue();
        verify(scenes).viewAccepted("device", "scene-two");
        sessions.beginSection("device");
        assertThat(sessions.resourceImageSnapshot("device")).isEmpty();
    }
}
