package com.zwbd.agentnexus.sdui.v2.transport;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.protocol.BinaryDataType;
import com.zwbd.agentnexus.sdui.v2.protocol.BinaryFrameCodecV2;
import com.zwbd.agentnexus.sdui.v2.protocol.EnvelopeCodec;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolException;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnection;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent;
import com.zwbd.agentnexus.sdui.v2.session.DeviceHandshake;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.anyString;

class DeviceSenderTest {

    private final List<DeviceSender> senders = new ArrayList<>();

    @AfterEach
    void stopSenders() {
        senders.forEach(DeviceSender::shutdown);
    }

    @Test
    void rejectsOversizedUtf8TextBeforeConnectionLookup() {
        DeviceConnectionRegistry connections = mock(DeviceConnectionRegistry.class);
        V2ProtocolProperties properties = new V2ProtocolProperties();
        properties.setMaxMessageBytes(4);
        DeviceSender sender = sender(connections, properties);

        assertFalse(sender.sendText("device-1", "ééé")); // 3 chars, 6 UTF-8 bytes

        verify(connections, never()).find(anyString());
    }

    @Test
    void binaryPayloadLimitLeavesRoomForHeaderWithinMessageLimit() {
        DeviceConnectionRegistry connections = mock(DeviceConnectionRegistry.class);
        V2ProtocolProperties properties = new V2ProtocolProperties();
        properties.setMaxBinaryFrameBytes(100);
        properties.setMaxMessageBytes(3);
        DeviceSender sender = sender(connections, properties);

        assertThrows(ProtocolException.class,
                () -> sender.sendBinary("device-1", BinaryDataType.IMAGE, new byte[3]));

        verify(connections, never()).find(anyString());
    }

    @Test
    void slowCanvasSenderDropsIntermediateFramesAndEventuallySendsLatest() throws Exception {
        DeviceConnectionRegistry connections = mock(DeviceConnectionRegistry.class);
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.isOpen()).thenReturn(true);
        DeviceConnection connection = new DeviceConnection(
                "device-1", 1, session, DeviceHandshake.pending("device-1"));
        when(connections.find("device-1")).thenReturn(java.util.Optional.of(connection));
        V2ProtocolProperties properties = new V2ProtocolProperties();
        properties.setMaxBinaryFrameBytes(128);
        properties.setMaxMessageBytes(129);
        DeviceSender sender = sender(connections, properties);

        CountDownLatch firstFrameEnteredSocket = new CountDownLatch(1);
        CountDownLatch releaseFirstFrame = new CountDownLatch(1);
        CountDownLatch latestFrameSent = new CountDownLatch(1);
        AtomicInteger concurrentWrites = new AtomicInteger();
        AtomicInteger maxConcurrentWrites = new AtomicInteger();
        AtomicReference<byte[]> finalPayload = new AtomicReference<>();
        AtomicInteger sentFrames = new AtomicInteger();
        org.mockito.Mockito.doAnswer(invocation -> {
            int active = concurrentWrites.incrementAndGet();
            maxConcurrentWrites.accumulateAndGet(active, Math::max);
            try {
                byte[] frame = ((org.springframework.web.socket.BinaryMessage) invocation.getArgument(0))
                        .getPayload().array();
                byte[] payload = BinaryFrameCodecV2.decode(frame, 128).payload();
                sentFrames.incrementAndGet();
                if (payload[0] == 0) {
                    firstFrameEnteredSocket.countDown();
                    assertTrue(releaseFirstFrame.await(2, TimeUnit.SECONDS));
                }
                finalPayload.set(payload);
                if (payload[0] == 100) {
                    latestFrameSent.countDown();
                }
                return null;
            } finally {
                concurrentWrites.decrementAndGet();
            }
        }).when(session).sendMessage(org.mockito.ArgumentMatchers.any());

        sender.sendCanvasFrame("device-1", new byte[]{0});
        assertTrue(firstFrameEnteredSocket.await(2, TimeUnit.SECONDS));
        for (int frame = 1; frame <= 100; frame++) {
            sender.sendCanvasFrame("device-1", new byte[]{(byte) frame});
        }
        assertEquals(99, sender.droppedCanvasFrames("device-1"));
        assertEquals(99, sender.droppedCanvasFrames());

        releaseFirstFrame.countDown();
        assertTrue(latestFrameSent.await(2, TimeUnit.SECONDS));
        assertEquals(2, sentFrames.get(), "only the in-flight frame and newest pending frame are sent");
        assertEquals(1, maxConcurrentWrites.get(), "one device must have a single Canvas drain");
        assertEquals(100, finalPayload.get()[0] & 0xff);
    }

    @Test
    void asynchronousCanvasSocketFailureCountsAsDroppedAndDoesNotPoisonFollowingFrames() throws Exception {
        DeviceConnectionRegistry connections = mock(DeviceConnectionRegistry.class);
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.isOpen()).thenReturn(true);
        DeviceConnection connection = new DeviceConnection(
                "device-1", 1, session, DeviceHandshake.pending("device-1"));
        when(connections.find("device-1")).thenReturn(java.util.Optional.of(connection));
        DeviceSender sender = sender(connections, new V2ProtocolProperties());

        AtomicInteger attempts = new AtomicInteger();
        CountDownLatch followingFrameSent = new CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation -> {
            int attempt = attempts.incrementAndGet();
            if (attempt == 1) {
                throw new IOException("simulated socket write failure");
            }
            followingFrameSent.countDown();
            return null;
        }).when(session).sendMessage(org.mockito.ArgumentMatchers.any(BinaryMessage.class));

        assertTrue(sender.sendCanvasFrame("device-1", BinaryDataType.CANVAS, new byte[]{1}),
                "async API reports queue acceptance");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (sender.droppedCanvasFrames("device-1") == 0 && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertEquals(1, sender.droppedCanvasFrames("device-1"),
                "a socket write failure must be visible in the existing dropped-frame counter");

        assertTrue(sender.sendCanvasFrame("device-1", BinaryDataType.CANVAS, new byte[]{2}));
        assertTrue(followingFrameSent.await(2, TimeUnit.SECONDS),
                "one failed async write must not terminate the device Canvas sender");
        assertEquals(1, sender.droppedCanvasFrames("device-1"));
    }

    @Test
    void canvasMaxFpsPacesLatestFramesWithoutLosingTheFinalFrame() throws Exception {
        DeviceConnectionRegistry connections = mock(DeviceConnectionRegistry.class);
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.isOpen()).thenReturn(true);
        DeviceConnection connection = new DeviceConnection(
                "device-1", 1, session, DeviceHandshake.pending("device-1"));
        when(connections.find("device-1")).thenReturn(java.util.Optional.of(connection));
        DeviceSender sender = sender(connections, new V2ProtocolProperties());

        CountDownLatch firstFrameEnteredSocket = new CountDownLatch(1);
        CountDownLatch releaseFirstFrame = new CountDownLatch(1);
        CountDownLatch secondFrameSent = new CountDownLatch(1);
        AtomicLong secondFrameAt = new AtomicLong();
        org.mockito.Mockito.doAnswer(invocation -> {
            byte[] encoded = ((BinaryMessage) invocation.getArgument(0)).getPayload().array();
            byte[] payload = BinaryFrameCodecV2.decode(encoded, 8_192).payload();
            if (payload[0] == 1) {
                firstFrameEnteredSocket.countDown();
                assertTrue(releaseFirstFrame.await(2, TimeUnit.SECONDS));
            } else if (payload[0] == 2) {
                secondFrameAt.set(System.nanoTime());
                secondFrameSent.countDown();
            }
            return null;
        }).when(session).sendMessage(org.mockito.ArgumentMatchers.any(BinaryMessage.class));

        long firstFrameAt = System.nanoTime();
        sender.sendCanvasFrame("device-1", BinaryDataType.CANVAS, new byte[]{1}, 2);
        assertTrue(firstFrameEnteredSocket.await(2, TimeUnit.SECONDS));
        sender.sendCanvasFrame("device-1", BinaryDataType.CANVAS, new byte[]{2}, 2);
        releaseFirstFrame.countDown();

        assertTrue(secondFrameSent.await(2, TimeUnit.SECONDS));
        assertTrue(TimeUnit.NANOSECONDS.toMillis(secondFrameAt.get() - firstFrameAt) >= 450,
                "2 FPS must leave approximately 500 ms between frame writes");
        assertEquals(0, sender.droppedCanvasFrames("device-1"),
                "the paced latest frame must not be lost while it waits");
    }

    @Test
    void canvasClosePausesNewFramesAndRestoresLatestPendingFrameOnFailure() throws Exception {
        DeviceConnectionRegistry connections = mock(DeviceConnectionRegistry.class);
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.isOpen()).thenReturn(true);
        DeviceConnection connection = new DeviceConnection(
                "device-1", 1, session, DeviceHandshake.pending("device-1"));
        when(connections.find("device-1")).thenReturn(java.util.Optional.of(connection));
        DeviceSender sender = sender(connections, new V2ProtocolProperties());

        CountDownLatch firstFrameEnteredSocket = new CountDownLatch(1);
        CountDownLatch releaseFirstFrame = new CountDownLatch(1);
        CountDownLatch restoredFrameSent = new CountDownLatch(1);
        List<Integer> sentFrames = new java.util.concurrent.CopyOnWriteArrayList<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            byte[] encoded = ((BinaryMessage) invocation.getArgument(0)).getPayload().array();
            int frame = BinaryFrameCodecV2.decode(encoded, 8_192).payload()[0] & 0xff;
            sentFrames.add(frame);
            if (frame == 1) {
                firstFrameEnteredSocket.countDown();
                assertTrue(releaseFirstFrame.await(2, TimeUnit.SECONDS));
            } else if (frame == 2) {
                restoredFrameSent.countDown();
            }
            return null;
        }).when(session).sendMessage(org.mockito.ArgumentMatchers.any(BinaryMessage.class));

        sender.sendCanvasFrame("device-1", new byte[]{1});
        assertTrue(firstFrameEnteredSocket.await(2, TimeUnit.SECONDS));
        sender.sendCanvasFrame("device-1", new byte[]{2});
        sender.pauseCanvasForClose("device-1");
        assertFalse(sender.sendCanvasFrame("device-1", BinaryDataType.CANVAS, new byte[]{3}),
                "frames must not enter the sender while canvas.close is pending");

        releaseFirstFrame.countDown();
        sender.resumeCanvasAfterFailedClose("device-1");

        assertTrue(restoredFrameSent.await(2, TimeUnit.SECONDS));
        assertEquals(List.of(1, 2), sentFrames,
                "failed close restores the previous latest frame and never leaks a newer close-time frame");
    }

    @Test
    void successfulCanvasCloseDiscardsPausedFrame() throws Exception {
        DeviceConnectionRegistry connections = mock(DeviceConnectionRegistry.class);
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.isOpen()).thenReturn(true);
        DeviceConnection connection = new DeviceConnection(
                "device-1", 1, session, DeviceHandshake.pending("device-1"));
        when(connections.find("device-1")).thenReturn(java.util.Optional.of(connection));
        DeviceSender sender = sender(connections, new V2ProtocolProperties());

        CountDownLatch firstFrameEnteredSocket = new CountDownLatch(1);
        CountDownLatch releaseFirstFrame = new CountDownLatch(1);
        CountDownLatch secondFrameSent = new CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation -> {
            byte[] encoded = ((BinaryMessage) invocation.getArgument(0)).getPayload().array();
            int frame = BinaryFrameCodecV2.decode(encoded, 8_192).payload()[0] & 0xff;
            if (frame == 1) {
                firstFrameEnteredSocket.countDown();
                assertTrue(releaseFirstFrame.await(2, TimeUnit.SECONDS));
            } else if (frame == 2) {
                secondFrameSent.countDown();
            }
            return null;
        }).when(session).sendMessage(org.mockito.ArgumentMatchers.any(BinaryMessage.class));

        sender.sendCanvasFrame("device-1", new byte[]{1});
        assertTrue(firstFrameEnteredSocket.await(2, TimeUnit.SECONDS));
        sender.sendCanvasFrame("device-1", new byte[]{2});
        sender.pauseCanvasForClose("device-1");
        sender.clearCanvasState("device-1");
        releaseFirstFrame.countDown();

        assertFalse(secondFrameSent.await(150, TimeUnit.MILLISECONDS),
                "a frame paused for an acknowledged close must be discarded");
    }

    @Test
    void takeoverDiscardsStaleFramesAndDoesNotRunCanvasWritersConcurrently() throws Exception {
        DeviceConnectionRegistry connections = mock(DeviceConnectionRegistry.class);
        WebSocketSession oldSession = mock(WebSocketSession.class);
        WebSocketSession newSession = mock(WebSocketSession.class);
        when(oldSession.isOpen()).thenReturn(true);
        when(newSession.isOpen()).thenReturn(true);
        AtomicReference<DeviceConnection> current = new AtomicReference<>(
                new DeviceConnection("device-1", 1, oldSession, DeviceHandshake.pending("device-1")));
        when(connections.find("device-1")).thenAnswer(ignored -> java.util.Optional.of(current.get()));
        DeviceSender sender = sender(connections, new V2ProtocolProperties());

        CountDownLatch oldWriteEntered = new CountDownLatch(1);
        CountDownLatch releaseOldWrite = new CountDownLatch(1);
        CountDownLatch newWriteEntered = new CountDownLatch(1);
        List<Integer> newSessionFrames = new java.util.concurrent.CopyOnWriteArrayList<>();
        AtomicInteger activeWrites = new AtomicInteger();
        AtomicInteger maxActiveWrites = new AtomicInteger();
        org.mockito.Mockito.doAnswer(invocation -> {
            int active = activeWrites.incrementAndGet();
            maxActiveWrites.accumulateAndGet(active, Math::max);
            try {
                oldWriteEntered.countDown();
                assertTrue(releaseOldWrite.await(2, TimeUnit.SECONDS));
                return null;
            } finally {
                activeWrites.decrementAndGet();
            }
        }).when(oldSession).sendMessage(org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.doAnswer(invocation -> {
            int active = activeWrites.incrementAndGet();
            maxActiveWrites.accumulateAndGet(active, Math::max);
            try {
                newWriteEntered.countDown();
                byte[] encoded = ((BinaryMessage) invocation.getArgument(0)).getPayload().array();
                newSessionFrames.add(BinaryFrameCodecV2.decode(encoded, 8_192).payload()[0] & 0xff);
                return null;
            } finally {
                activeWrites.decrementAndGet();
            }
        }).when(newSession).sendMessage(org.mockito.ArgumentMatchers.any());

        sender.sendCanvasFrame("device-1", new byte[]{1});
        assertTrue(oldWriteEntered.await(2, TimeUnit.SECONDS));
        sender.sendCanvasFrame("device-1", new byte[]{99});
        current.set(new DeviceConnection(
                "device-1", 2, newSession, DeviceHandshake.pending("device-1")));
        sender.onConnectionTakenOver(new DeviceConnectionTakenOverEvent("device-1", 1, 2));
        assertFalse(sender.sendCanvasFrame("device-1", BinaryDataType.CANVAS, new byte[]{2}),
                "the new connection must not receive frames before its view is reinitialized");

        boolean newGenerationStartedBeforeOldFinished = newWriteEntered.await(200, TimeUnit.MILLISECONDS);
        releaseOldWrite.countDown();
        assertFalse(newGenerationStartedBeforeOldFinished,
                "a new session must not start a Canvas writer while the old generation is still writing");

        // device.ready restores the active view; only after that may new Canvas frames enter the sender.
        sender.clearCanvasState("device-1");
        assertTrue(sender.sendCanvasFrame("device-1", BinaryDataType.CANVAS, new byte[]{2}));
        assertTrue(newWriteEntered.await(2, TimeUnit.SECONDS));
        assertEquals(1, maxActiveWrites.get());
        assertEquals(List.of(2), newSessionFrames, "the stale queued frame must not cross generations");
    }

    @Test
    void queuedControlMessageIsSentBeforeNextPendingCanvasFrame() throws Exception {
        DeviceConnectionRegistry connections = mock(DeviceConnectionRegistry.class);
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.isOpen()).thenReturn(true);
        DeviceConnection connection = new DeviceConnection(
                "device-1", 1, session, DeviceHandshake.pending("device-1"));
        when(connections.find("device-1")).thenReturn(java.util.Optional.of(connection));
        DeviceSender sender = sender(connections, new V2ProtocolProperties());
        CountDownLatch firstCanvasEntered = new CountDownLatch(1);
        CountDownLatch releaseFirstCanvas = new CountDownLatch(1);
        CountDownLatch secondCanvasSent = new CountDownLatch(1);
        List<String> sendOrder = new java.util.concurrent.CopyOnWriteArrayList<>();

        org.mockito.Mockito.doAnswer(invocation -> {
            BinaryMessage message = invocation.getArgument(0);
            int frame = BinaryFrameCodecV2.decode(message.getPayload().array(), 8_192).payload()[0] & 0xff;
            sendOrder.add("canvas-" + frame);
            if (frame == 1) {
                firstCanvasEntered.countDown();
                assertTrue(releaseFirstCanvas.await(2, TimeUnit.SECONDS));
            } else if (frame == 2) {
                secondCanvasSent.countDown();
            }
            return null;
        }).when(session).sendMessage(org.mockito.ArgumentMatchers.any(BinaryMessage.class));
        org.mockito.Mockito.doAnswer(invocation -> {
            TextMessage message = invocation.getArgument(0);
            sendOrder.add(message.getPayload());
            return null;
        }).when(session).sendMessage(org.mockito.ArgumentMatchers.any(TextMessage.class));

        sender.sendCanvasFrame("device-1", new byte[]{1});
        assertTrue(firstCanvasEntered.await(2, TimeUnit.SECONDS));
        sender.sendCanvasFrame("device-1", new byte[]{2});
        Thread controlSender = new Thread(() -> sender.sendText("device-1", "control"));
        controlSender.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (sender.inFlight("device-1") == 0 && System.nanoTime() < deadline) {
            Thread.yield();
        }
        assertEquals(1, sender.inFlight("device-1"), "control must be queued before releasing Canvas");

        releaseFirstCanvas.countDown();
        assertTrue(secondCanvasSent.await(2, TimeUnit.SECONDS));
        controlSender.join(2_000);
        assertFalse(controlSender.isAlive());
        assertEquals(List.of("canvas-1", "control", "canvas-2"), sendOrder);
    }

    private DeviceSender sender(DeviceConnectionRegistry connections, V2ProtocolProperties properties) {
        DeviceSender sender = new DeviceSender(connections,
                new EnvelopeCodec(new ObjectMapper()), properties);
        senders.add(sender);
        return sender;
    }
}
