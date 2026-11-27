package com.zwbd.agentnexus.sdui.v2.display;

import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import com.zwbd.agentnexus.sdui.v2.protocol.BinaryDataType;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceSender;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentCaptor.forClass;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DisplayCommandServiceTest {

    private static final String DEVICE = "device-1";

    private DisplaySessionService sessions;
    private PlatformRequestService requests;
    private CapabilityQueryService capabilities;
    private SectionViewResolver sectionViews;
    private DeviceSender sender;
    private DisplayCommandService display;

    @BeforeEach
    void setUp() {
        sessions = new DisplaySessionService();
        requests = mock(PlatformRequestService.class);
        capabilities = mock(CapabilityQueryService.class);
        sectionViews = mock(SectionViewResolver.class);
        sender = mock(DeviceSender.class);
        display = new DisplayCommandService(sessions, requests, sender,
                sectionViews, capabilities, new MenuSectionTokenResolver(mock(com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService.class)));
        when(requests.send(eq(DEVICE), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
    }

    @Test
    void rejectsCanvasExceedingTheDeviceFrameLimitBeforeOpeningSession() {
        installSchema(64, List.of(1));

        assertThrows(IllegalArgumentException.class,
                () -> display.openCanvas(DEVICE, 16, 16, 16, 10, palette(16)));

        assertEquals(DisplaySessionService.ViewMode.NONE, sessions.modeOf(DEVICE));
        verify(requests, never()).send(eq(DEVICE), any(), any());
    }

    @Test
    void rejectsCanvasColorDepthNotDeclaredByTheDevice() {
        installSchema(8192, List.of(1));

        assertThrows(IllegalArgumentException.class,
                () -> display.openCanvas(DEVICE, 16, 16, 16, 10, palette(16)));

        assertEquals(DisplaySessionService.ViewMode.NONE, sessions.modeOf(DEVICE));
        verify(requests, never()).send(eq(DEVICE), any(), any());
    }

    @Test
    void rejectsCanvasResolutionNotDeclaredByTheDevice() {
        installSchema(8192, List.of(1, 2, 4));

        assertThrows(IllegalArgumentException.class,
                () -> display.openCanvas(DEVICE, 32, 32, 2, 10, palette(2)));

        assertEquals(DisplaySessionService.ViewMode.NONE, sessions.modeOf(DEVICE));
        verify(requests, never()).send(eq(DEVICE), any(), any());
    }





    @Test
    void rejectsPaletteEntriesOutsideUnsignedRgb565BeforeOpeningCanvas() {
        installSchema(8192, List.of(1, 2, 4));
        int[] invalidPalette = palette(2);
        invalidPalette[1] = 65_536;

        assertThrows(IllegalArgumentException.class,
                () -> display.openCanvas(DEVICE, 16, 16, 2, 10, invalidPalette));

        assertEquals(DisplaySessionService.ViewMode.NONE, sessions.modeOf(DEVICE));
        verify(requests, never()).send(eq(DEVICE), any(), any());
    }



    @Test
    void rejectsNonPositiveCanvasFrameRateBeforeOpeningSession() {
        installSchema(8192, List.of(1, 2, 4));

        assertThrows(IllegalArgumentException.class,
                () -> display.openCanvas(DEVICE, 16, 16, 2, 0, palette(2)));

        assertEquals(DisplaySessionService.ViewMode.NONE, sessions.modeOf(DEVICE));
        verify(requests, never()).send(eq(DEVICE), any(), any());
    }

    @Test
    void passesCanvasFrameRateToBoundedSender() {
        installSchema(8192, List.of(1, 2, 4));
        display.openCanvas(DEVICE, 16, 16, 2, 5, palette(2)).join();
        when(sender.sendCanvasFrame(eq(DEVICE), eq(BinaryDataType.CANVAS), any(byte[].class), eq(5)))
                .thenReturn(true);

        boolean queued = display.sendCanvasFrame(DEVICE, new byte[32]);

        assertEquals(true, queued);
        verify(sender).sendCanvasFrame(eq(DEVICE), eq(BinaryDataType.CANVAS), any(byte[].class), eq(5));
    }

    @Test
    void acceptsCanvasWithinReportedResolutionColorAndFrameLimits() {
        installSchema(8192, List.of(1, 2, 4));

        display.openCanvas(DEVICE, 16, 16, 2, 10, palette(2));

        assertEquals(DisplaySessionService.ViewMode.CANVAS, sessions.modeOf(DEVICE));
        verify(requests).send(eq(DEVICE), eq("display.canvas.open"), any());
    }



    @Test
    void rejectedCanvasOpenPreservesCurrentSectionAndItsSnapshot() {
        installSchema(8192, List.of(1, 2, 4));
        sessions.beginSection(DEVICE);
        when(requests.send(eq(DEVICE), eq("display.canvas.open"), any()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("invalid_value")));

        var result = display.openCanvas(DEVICE, 16, 16, 2, 10, palette(2)).join();

        assertEquals("invalid_value", result.error());
        assertEquals(DisplaySessionService.ViewMode.SECTION, sessions.modeOf(DEVICE));
        verify(sectionViews, never()).forget(DEVICE);
        verify(sender).pauseCanvasForClose(DEVICE);
        verify(sender).resumeCanvasAfterFailedClose(DEVICE);
        verify(sender, never()).clearCanvasState(DEVICE);
    }

    @Test
    void rejectedSectionSetPreservesCurrentCanvasSession() {
        sessions.openCanvas(DEVICE, 16, 16, 2, 10);
        when(requests.send(eq(DEVICE), eq("display.section.set"), any()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("invalid_value")));

        var result = display.sendSection(DEVICE, java.util.Map.of("sectionId", "home")).join();

        assertEquals("invalid_value", result.error());
        assertEquals(DisplaySessionService.ViewMode.CANVAS, sessions.modeOf(DEVICE));
        verify(sender).pauseCanvasForClose(DEVICE);
        verify(sender).resumeCanvasAfterFailedClose(DEVICE);
        verify(sender, never()).clearCanvasState(DEVICE);
    }

    @Test
    void acceptedSectionTransitionClearsPreviousCanvasDrain() {
        sessions.openCanvas(DEVICE, 16, 16, 2, 10);

        var result = display.sendSection(DEVICE, java.util.Map.of("type", "text_section", "text", "ready")).join();

        assertEquals(true, result.ok());
        assertEquals(DisplaySessionService.ViewMode.SECTION, sessions.modeOf(DEVICE));
        verify(sender).pauseCanvasForClose(DEVICE);
        verify(sender).clearCanvasState(DEVICE);
        verify(sender, never()).resumeCanvasAfterFailedClose(DEVICE);
    }

    @Test
    void convertsPlatformSectionSnapshotToTerminalWireShape() {
        Map<String, Object> section = Map.of(
                "sectionId", "device_default",
                "sectionType", "text_section",
                "fields", Map.of("title", "设备已就绪", "text", "AgentNexus\n尚未安装业务"));

        display.sendSection(DEVICE, section, "scene-1").join();

        var body = forClass(Object.class);
        verify(requests).send(eq(DEVICE), eq("display.section.set"), body.capture());
        assertEquals(Map.of(
                "type", "text_section",
                "scene_id", "scene-1",
                "title", "设备已就绪",
                "text", "AgentNexus\n尚未安装业务"), body.getValue());
    }

    @Test
    void rejectedCanvasClosePreservesActiveSession() {
        sessions.openCanvas(DEVICE, 16, 16, 2, 10);
        when(requests.send(eq(DEVICE), eq("display.canvas.close"), any()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("invalid_value")));

        var result = display.closeCanvas(DEVICE).join();

        assertEquals("invalid_value", result.error());
        assertEquals(DisplaySessionService.ViewMode.CANVAS, sessions.modeOf(DEVICE));
        verify(sender).pauseCanvasForClose(DEVICE);
        verify(sender).resumeCanvasAfterFailedClose(DEVICE);
        verify(sender, never()).clearCanvasState(DEVICE);
    }

    @Test
    void acceptedCanvasCloseClearsSessionAndSenderState() {
        sessions.openCanvas(DEVICE, 16, 16, 2, 10);

        var result = display.closeCanvas(DEVICE).join();

        assertEquals(true, result.ok());
        assertEquals(DisplaySessionService.ViewMode.NONE, sessions.modeOf(DEVICE));
        verify(sender).pauseCanvasForClose(DEVICE);
        verify(sender).clearCanvasState(DEVICE);
        verify(sender, never()).resumeCanvasAfterFailedClose(DEVICE);
    }







    @Test
    void businessClearAlsoDropsCanvasSenderState() {
        sessions.openCanvas(DEVICE, 16, 16, 2, 10);

        display.clear(DEVICE);

        assertEquals(DisplaySessionService.ViewMode.NONE, sessions.modeOf(DEVICE));
        verify(sender).clearCanvasState(DEVICE);
    }

    private void installSchema(int maxFrameBytes, List<Integer> colorBits) {
        CapabilitySchemaV2 schema = new CapabilitySchemaV2("lcd085.v2", "2", "test",
                List.of(), List.of(), new CapabilitySchemaV2.Surface(
                new CapabilitySchemaV2.ScreenSpec(128, 128, false),
                new CapabilitySchemaV2.UiSpec(List.of("text_section"), List.of("template", "image", "canvas")),
                new CapabilitySchemaV2.ImageSpec(maxFrameBytes),
                new CapabilitySchemaV2.CanvasSpec(List.of("16x16"), colorBits, 10),
                new CapabilitySchemaV2.AudioSpec(List.of("pcm_s16le"), 22050, null)));
        when(capabilities.schemaOf(DEVICE)).thenReturn(Optional.of(schema));
    }

    private static int[] palette(int size) {
        return new int[size];
    }
}
