package com.zwbd.agentnexus.sdui.resource.catalog;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SdrResourceCodecRgbSequenceTest {

    private static Map<String, Object> frame(int millis, String... colors) {
        return Map.of("duration_ms", millis, "pixels", List.of(colors));
    }

    @Test
    void encodesAndValidatesWithTerminalLayout() {
        byte[] bytes = SdrResourceCodec.encodeRgbSequence(List.of(
                frame(100, "#FF0000", "#00FF00"),
                frame(250, "#0000FF", "#FFFFFF")), 60, 3, "hold");

        var validated = SdrResourceCodec.validate(bytes, SdrResourceCodec.Type.RGB_SEQUENCE);
        assertEquals("rgb_sequence", validated.type().wireName());
        assertEquals(bytes.length, validated.size());
        // 头 64 + 2 帧 ×（4 字节时长 + 2 像素 × 3 字节）
        assertEquals(64 + 2 * (4 + 6), bytes.length);
        assertEquals(2, bytes[12]);      // 帧数
        assertEquals(2, bytes[14]);      // 像素数
        assertEquals(60, bytes[15]);     // 亮度
        assertEquals(3, bytes[16]);      // repeat
        assertEquals(0, bytes[18]);      // end_action=hold
    }

    @Test
    void rejectsOutOfRangeFrameData() {
        assertThrows(IllegalArgumentException.class,
                () -> SdrResourceCodec.encodeRgbSequence(List.of(), 100, 1, "hold"));
        assertThrows(IllegalArgumentException.class,
                () -> SdrResourceCodec.encodeRgbSequence(List.of(frame(10, "#FF0000")), 100, 1, "hold"));
        assertThrows(IllegalArgumentException.class,
                () -> SdrResourceCodec.encodeRgbSequence(List.of(frame(100, "#FF0000", "#00FF00"),
                        frame(100, "#FF0000")), 100, 1, "hold"));
        assertThrows(IllegalArgumentException.class,
                () -> SdrResourceCodec.encodeRgbSequence(List.of(frame(100, "red")), 100, 1, "hold"));
        assertThrows(IllegalArgumentException.class,
                () -> SdrResourceCodec.encodeRgbSequence(List.of(frame(100, "#FF0000")), 101, 1, "hold"));
        assertThrows(IllegalArgumentException.class,
                () -> SdrResourceCodec.encodeRgbSequence(List.of(frame(100, "#FF0000")), 100, 1, "blink"));
    }

    @Test
    void validationRejectsPayloadThatDoesNotMatchHeader() {
        byte[] bytes = SdrResourceCodec.encodeRgbSequence(List.of(frame(100, "#FF0000")), 50, 1, "off");
        bytes[12] = 2; // 头部声明两帧，实际只有一帧
        assertThrows(IllegalArgumentException.class,
                () -> SdrResourceCodec.validate(bytes, SdrResourceCodec.Type.RGB_SEQUENCE));
    }
}
