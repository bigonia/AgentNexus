package com.zwbd.agentnexus.sdui.v2.local;

import com.zwbd.agentnexus.sdui.v2.protocol.SdResourceBlockCodec;
import com.zwbd.agentnexus.sdui.v2.transport.V2Contexts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

class LocalRecordingProtocolTest {
    @TempDir Path directory;

    @Test
    void readOnlyCompletesForExpectedConnectionIdentityOffsetAndLength() {
        var sink = new ResourceReadBinarySink();
        String transfer = "0123456789abcdef0123456789abcdef";
        var pending = sink.await("device", 2, transfer, 64, 4);
        byte[] payload = SdResourceBlockCodec.encode(transfer, 64, new byte[]{1, 2, 3, 4});
        assertFalse(sink.onData(new V2Contexts.BinaryContext("device", 1, payload)));
        assertFalse(sink.onData(new V2Contexts.BinaryContext("device", 2,
                SdResourceBlockCodec.encode(transfer, 65, new byte[]{1, 2, 3, 4}))));
        assertFalse(sink.onData(new V2Contexts.BinaryContext("device", 2,
                SdResourceBlockCodec.encode(transfer, 64, new byte[]{1, 2}))));
        assertFalse(pending.isDone());
        assertTrue(sink.onData(new V2Contexts.BinaryContext("device", 2, payload)));
        assertArrayEquals(new byte[]{1, 2, 3, 4}, pending.join());
    }

    @Test
    void verifiesCompleteSdrBytesAndRejectsPayloadCorruption() throws Exception {
        var bytes = ByteBuffer.allocate(68).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(0x31524453).put((byte) 1).put((byte) 2).putShort((short) 64).putInt(4);
        bytes.putInt(20, 22050).put(24, (byte) 1).putInt(64, 123);
        Path file = directory.resolve("segment.sdr");
        Files.write(file, bytes.array());
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.array()));
        var segment = new LocalRecordingStore.Segment(0, hash, 68, 0, 2, 68, true);
        assertDoesNotThrow(() -> LocalRecordingService.verify(file, segment));
        bytes.put(65, (byte) 8);
        Files.write(file, bytes.array());
        assertEquals("hash_mismatch", assertThrows(IllegalStateException.class,
                () -> LocalRecordingService.verify(file, segment)).getMessage());
    }

    @Test
    void rejectsMalformedHeaderEvenWhenContentHashMatches() throws Exception {
        var bytes = ByteBuffer.allocate(68).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(0x31524453).put((byte) 1).put((byte) 2).putShort((short) 64).putInt(4);
        bytes.putInt(20, 22050).put(24, (byte) 1).put(60, (byte) 1);
        Path file = directory.resolve("bad.sdr");
        Files.write(file, bytes.array());
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.array()));
        var segment = new LocalRecordingStore.Segment(0, hash, 68, 0, 2, 68, false);
        assertEquals("invalid_resource", assertThrows(IllegalStateException.class,
                () -> LocalRecordingService.verify(file, segment)).getMessage());
    }
}
