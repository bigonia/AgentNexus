package com.zwbd.agentnexus.sdui.v2.protocol;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * v2 二进制帧编解码：单首字节类型、首字节取值与上限。
 *
 * <p>取值来自终端接入指南 §9 的 Binary 类型表，帧头只有首字节。</p>
 */
class BinaryFrameCodecV2Test {

    private static final int MAX = 8192;

    @Test
    @DisplayName("首字节取值与终端类型表一致")
    void firstBytesMatchTerminalTable() {
        assertEquals(0x11, BinaryDataType.AUDIO_UPLINK.code());
        assertEquals(0x12, BinaryDataType.AUDIO_DOWNLINK.code());
        assertEquals(0x21, BinaryDataType.IMAGE.code());
        assertEquals(0x22, BinaryDataType.CANVAS.code());
        assertEquals(0x31, BinaryDataType.SCHEMA_CHUNK.code());
    }

    @Test
    @DisplayName("编码后可原样解码并保留数据类型")
    void roundTrips() {
        byte[] payload = {1, 2, 3, 4, 5};

        byte[] frame = BinaryFrameCodecV2.encode(BinaryDataType.CANVAS, payload, MAX);
        assertEquals(BinaryFrameCodecV2.HEADER_SIZE + payload.length, frame.length);
        assertEquals(0x22, frame[0] & 0xFF);

        BinaryFrameCodecV2.DecodedFrame decoded = BinaryFrameCodecV2.decode(frame, MAX);
        assertEquals(BinaryDataType.CANVAS, decoded.dataType());
        assertArrayEquals(payload, decoded.payload());
    }

    @Test
    @DisplayName("空 payload 合法，帧只有一个字节")
    void allowsEmptyPayload() {
        byte[] frame = BinaryFrameCodecV2.encode(BinaryDataType.AUDIO_DOWNLINK, new byte[0], MAX);
        assertEquals(BinaryFrameCodecV2.HEADER_SIZE, frame.length);
        assertEquals(0, BinaryFrameCodecV2.decode(frame, MAX).payload().length);
    }

    @Test
    @DisplayName("超过单帧上限时拒绝编码")
    void rejectsOversizedPayloadOnEncode() {
        ProtocolException error = assertThrows(ProtocolException.class,
                () -> BinaryFrameCodecV2.encode(BinaryDataType.IMAGE, new byte[MAX + 1], MAX));
        assertEquals(ProtocolErrors.FRAME_TOO_LARGE, error.code());
    }

    @Test
    @DisplayName("负载超过上限时拒绝解码")
    void rejectsOversizedPayloadOnDecode() {
        byte[] frame = BinaryFrameCodecV2.encode(BinaryDataType.IMAGE, new byte[64], MAX);
        assertEquals(ProtocolErrors.FRAME_TOO_LARGE,
                assertThrows(ProtocolException.class, () -> BinaryFrameCodecV2.decode(frame, 16)).code());
    }

    @Test
    @DisplayName("帧长即负载长度，不再有独立长度字段可篡改")
    void lengthFollowsFrameSize() {
        byte[] frame = BinaryFrameCodecV2.encode(BinaryDataType.SCHEMA_CHUNK, new byte[772], MAX);
        assertEquals(773, frame.length);
        assertEquals(772, BinaryFrameCodecV2.decode(frame, MAX).payload().length);
    }

    @Test
    @DisplayName("未知首字节被拒绝：终端新增类型时平台记录并丢弃")
    void rejectsUnknownDataType() {
        byte[] frame = {0x53, 0x44, 0x00};
        assertEquals(ProtocolErrors.INVALID_ENVELOPE,
                assertThrows(ProtocolException.class, () -> BinaryFrameCodecV2.decode(frame, MAX)).code());
    }

    @Test
    @DisplayName("空帧被拒绝")
    void rejectsEmptyFrame() {
        assertEquals(ProtocolErrors.INVALID_ENVELOPE,
                assertThrows(ProtocolException.class, () -> BinaryFrameCodecV2.decode(new byte[0], MAX)).code());
        assertEquals(ProtocolErrors.INVALID_ENVELOPE,
                assertThrows(ProtocolException.class, () -> BinaryFrameCodecV2.decode(null, MAX)).code());
    }
}
