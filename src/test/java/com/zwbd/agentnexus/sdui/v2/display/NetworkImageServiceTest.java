package com.zwbd.agentnexus.sdui.v2.display;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry;
import com.zwbd.agentnexus.sdui.v2.protocol.BinaryDataType;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.resource.SdCommandService;
import com.zwbd.agentnexus.sdui.v2.resource.SdEventAwaiter;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceSender;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import com.zwbd.agentnexus.sdui.v2.transport.V2Contexts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class NetworkImageServiceTest {
    private final PlatformRequestService requests = mock(PlatformRequestService.class);
    private final SdCommandService commands = mock(SdCommandService.class);
    private final DeviceConnectionRegistry connections = mock(DeviceConnectionRegistry.class);
    private final DeviceSender sender = mock(DeviceSender.class);
    private final DisplaySessionService sessions = new DisplaySessionService();
    private final SectionViewResolver sections = mock(SectionViewResolver.class);
    private final DeviceTenantScope tenant = mock(DeviceTenantScope.class);
    private final TerminalSceneRegistry scenes = mock(TerminalSceneRegistry.class);
    private final CompletableFuture<PlatformRequestService.Outcome> beginResult = new CompletableFuture<>();
    private final CountDownLatch firstChunk = new CountDownLatch(1);
    private final CountDownLatch beginDispatched = new CountDownLatch(1);
    private final AtomicReference<Map<String, Object>> beginBody = new AtomicReference<>();
    private final byte[] image = fixtureImage();
    private NetworkImageService service;

    private static byte[] fixtureImage() {
        try {
            var image = new java.awt.image.BufferedImage(128, 128, java.awt.image.BufferedImage.TYPE_INT_RGB);
            var bytes = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(image, "png", bytes);
            return bytes.toByteArray();
        } catch (java.io.IOException error) { throw new IllegalStateException(error); }
    }

    @BeforeEach
    void setUp() {
        GlobalContext.clear();
        sessions.beginSection("device");
        when(tenant.callWith(eq("device"), any())).thenAnswer(call -> ((Supplier<?>) call.getArgument(1)).get());
        when(scenes.allowsView("device", "scene")).thenReturn(true);
        when(connections.currentGeneration("device")).thenReturn(7L);
        when(connections.isCurrent("device", 7)).thenReturn(true);
        var info = JsonNodeFactory.instance.objectNode().put("width", 128).put("height", 128)
                .put("max_image_bytes", 1048576);
        when(commands.execute(eq("device"), eq(V2Names.DISPLAY_INFO_GET), isNull(), eq(V2Names.DISPLAY_INFO_EVENT),
                isNull(), anyLong(), eq(7L))).thenReturn(CompletableFuture.completedFuture(
                new SdCommandService.CommandOutcome("info", 7, true, null, info)));
        var begin = mock(PlatformRequestService.PreparedRequest.class);
        when(begin.requestId()).thenReturn("origin");
        when(begin.connectionGeneration()).thenReturn(7L);
        when(begin.result()).thenReturn(beginResult);
        when(begin.dispatch()).thenAnswer(call -> { beginDispatched.countDown(); return true; });
        when(requests.prepare(eq("device"), eq(V2Names.DISPLAY_IMAGE_BEGIN), any(), anyLong())).thenAnswer(call -> {
            beginBody.set(call.getArgument(2));
            return begin;
        });
        when(requests.send(eq("device"), eq(V2Names.DISPLAY_IMAGE_END), isNull()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        service = new NetworkImageService(requests, commands, mock(SdEventAwaiter.class), connections,
                sender, sessions, sections, tenant, scenes);
        when(sender.sendBinary(eq("device"), eq(BinaryDataType.IMAGE), any(), eq(7L))).thenAnswer(call -> {
            firstChunk.countDown();
            return true;
        });
    }

    @AfterEach
    void close() {
        service.close();
        GlobalContext.clear();
    }

    private CompletableFuture<PlatformRequestService.Outcome> start() throws Exception {
        var pending = service.show("device", image, "scene", true);
        assertTrue(beginDispatched.await(2, TimeUnit.SECONDS));
        beginResult.complete(PlatformRequestService.Outcome.success());
        return pending;
    }

    private ObjectNode state(long offset, String state) {
        return JsonNodeFactory.instance.objectNode().put("transfer_id", (String) beginBody.get().get("transfer_id"))
                .put("origin_request_id", "origin").put("request_id", "origin")
                .put("size", image.length).put("offset", offset).put("state", state);
    }

    private void emit(long generation, ObjectNode body) {
        service.onEvent(new V2Contexts.EventContext("device", generation, V2Names.DISPLAY_IMAGE_STATE, body));
    }

    @Test
    void ignoresEventsFromAnOldConnectionOrDifferentOperation() throws Exception {
        var pending = start();
        assertTrue(firstChunk.await(2, TimeUnit.SECONDS));
        emit(6, state(image.length, "failed").put("error", "old_connection"));
        emit(7, state(image.length, "failed").put("origin_request_id", "old-origin"));
        assertFalse(pending.isDone());
        emit(7, state(image.length, "displayed"));
        assertTrue(pending.get(2, TimeUnit.SECONDS).ok());
        verify(scenes).viewAccepted("device", "scene");
    }

    @Test
    void rejectsAcknowledgementsBeyondTheDeclaredFileSize() throws Exception {
        var pending = start();
        assertTrue(firstChunk.await(2, TimeUnit.SECONDS));
        emit(7, state(image.length + 1L, "displayed"));
        assertEquals("invalid_image_state", pending.get(2, TimeUnit.SECONDS).error());
        assertEquals(DisplaySessionService.ViewMode.SECTION, sessions.modeOf("device"));
        verify(sections, never()).forget("device");
    }

    @Test
    void cancellationStopsTheProducerAndCancelsTheAcceptedReception() throws Exception {
        var pending = start();
        assertTrue(firstChunk.await(2, TimeUnit.SECONDS));
        pending.cancel(false);
        verify(requests, timeout(2000)).send("device", V2Names.DISPLAY_IMAGE_END, null);
        assertEquals(DisplaySessionService.ViewMode.SECTION, sessions.modeOf("device"));
    }

    @Test
    void connectionTakeoverCannotReplayAnOldRamTransfer() throws Exception {
        var pending = start();
        assertTrue(firstChunk.await(2, TimeUnit.SECONDS));
        service.takenOver(new DeviceConnectionTakenOverEvent("device", 7, 8));
        assertEquals("image_transfer_cancelled", pending.get(2, TimeUnit.SECONDS).error());
        verify(requests, never()).send(eq("device"), eq(V2Names.DISPLAY_IMAGE_END), any());
        assertEquals(DisplaySessionService.ViewMode.SECTION, sessions.modeOf("device"));
    }

    @Test
    void queriesStatusAfterALostProgressEvent() throws Exception {
        when(commands.execute(eq("device"), eq(V2Names.DISPLAY_IMAGE_STATUS), isNull(), eq(V2Names.DISPLAY_IMAGE_STATE),
                isNull(), anyLong(), eq(7L))).thenAnswer(call -> CompletableFuture.completedFuture(
                new SdCommandService.CommandOutcome("fresh-query", 7, true, null, state(image.length, "displayed"))));
        var pending = start();
        assertTrue(pending.get(8, TimeUnit.SECONDS).ok());
        verify(commands).execute(eq("device"), eq(V2Names.DISPLAY_IMAGE_STATUS), isNull(),
                eq(V2Names.DISPLAY_IMAGE_STATE), isNull(), anyLong(), eq(7L));
    }

    @Test
    void rejectsAConcurrentImageBeforeSendingAnotherBegin() throws Exception {
        var pending = service.show("device", image, "scene", true);
        assertTrue(beginDispatched.await(2, TimeUnit.SECONDS));
        assertEquals("busy", service.show("device", image, "scene", true).get().error());
        beginResult.complete(PlatformRequestService.Outcome.failure("resource_limit"));
        assertEquals("resource_limit", pending.get(2, TimeUnit.SECONDS).error());
        verify(requests, never()).send(eq("device"), eq(V2Names.DISPLAY_IMAGE_END), any());
    }
}
