package com.zwbd.agentnexus.sdui.v2.display;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 主视图互斥与图片/Canvas 生命周期。
 */
class DisplaySessionServiceTest {

    private final DisplaySessionService sessions = new DisplaySessionService();

    private static byte[] canvasFrame(int width, int height, int paletteSize) {
        return new byte[PaletteImageCodec.expectedIndexBytes(width * height, paletteSize)];
    }

    @Test
    @DisplayName("初始无主视图")
    void startsEmpty() {
        assertEquals(DisplaySessionService.ViewMode.NONE, sessions.modeOf("dev-1"));
        assertFalse(sessions.hasActiveView("dev-1"));
    }



    @Test
    @DisplayName("切换主视图会清除上一会话的参数")
    void switchingClearsPreviousSpec() {
        sessions.openCanvas("dev-1", 32, 32, 16, 10);
        assertTrue(sessions.canvasSpec("dev-1").isPresent());

        sessions.beginSection("dev-1");
        assertTrue(sessions.canvasSpec("dev-1").isEmpty(), "切到 Section 后不应残留 Canvas 会话");
    }









    @Test
    void remembersDisplayedImageAsAnIndependentFileSnapshot() {
        byte[] file = {1, 2, 3};
        sessions.rememberImage("dev-1", new DisplaySessionService.ImageSnapshot(
                new DisplaySessionService.ImageSpec(240, 240, "png", file.length), file));
        file[0] = 9;
        assertEquals(1, sessions.imageSnapshot("dev-1").orElseThrow().frame()[0]);
        assertEquals(DisplaySessionService.ViewMode.IMAGE, sessions.modeOf("dev-1"));
        sessions.beginSection("dev-1");
        assertTrue(sessions.imageSnapshot("dev-1").isEmpty());
    }

    @Test
    @DisplayName("Canvas 会话内接受合法帧并计数")
    void acceptsValidCanvasFrames() {
        sessions.openCanvas("dev-1", 32, 32, 16, 10);

        assertTrue(sessions.onCanvasFrame("dev-1", canvasFrame(32, 32, 16)));
        assertTrue(sessions.onCanvasFrame("dev-1", canvasFrame(32, 32, 16)));

        var state = sessions.snapshot("dev-1");
        assertEquals(2L, state.canvasFramesReceived());
        assertEquals(0L, state.canvasFramesRejected());
    }

    @Test
    @DisplayName("Canvas 快照只保留最新帧并复制数据")
    void snapshotsLatestCanvasFrame() {
        int[] palette = new int[16];
        byte[] first = canvasFrame(32, 32, 16);
        byte[] latest = canvasFrame(32, 32, 16);
        latest[0] = 7;
        sessions.openCanvas("dev-1", 32, 32, 16, 10);
        sessions.setCanvasPalette("dev-1", palette);
        sessions.onCanvasFrame("dev-1", first);
        sessions.rememberCanvasFrame("dev-1", first);
        sessions.onCanvasFrame("dev-1", latest);
        sessions.rememberCanvasFrame("dev-1", latest);
        latest[0] = 0;

        assertEquals(7, sessions.canvasSnapshot("dev-1").orElseThrow().frame()[0]);
    }

    @Test
    @DisplayName("长度错误的 Canvas 帧被拒绝但会话保持")
    void rejectsMalformedCanvasFrame() {
        sessions.openCanvas("dev-1", 32, 32, 16, 10);

        assertFalse(sessions.onCanvasFrame("dev-1", new byte[10]));

        var state = sessions.snapshot("dev-1");
        assertEquals(0L, state.canvasFramesReceived());
        assertEquals(1L, state.canvasFramesRejected());
        assertEquals(DisplaySessionService.ViewMode.CANVAS, sessions.modeOf("dev-1"));
    }

    @Test
    @DisplayName("重新打开会话后旧调色板对应的帧长度不匹配会被拒绝")
    void rejectsFrameFromPreviousPalette() {
        sessions.openCanvas("dev-1", 32, 32, 4, 10);

        int pixelCount = 32 * 32;
        byte[] fourColorFrame = new byte[PaletteImageCodec.expectedIndexBytes(pixelCount, 4)];
        assertTrue(sessions.onCanvasFrame("dev-1", fourColorFrame));

        // 以 2 色重开会话后，4 色的帧长度超出期望，应被拒绝
        sessions.openCanvas("dev-1", 32, 32, 2, 10);
        assertFalse(sessions.onCanvasFrame("dev-1", fourColorFrame));
    }

    @Test
    @DisplayName("无 Canvas 会话时帧被拒绝")
    void rejectsFrameWithoutSession() {
        assertFalse(sessions.onCanvasFrame("dev-1", canvasFrame(32, 32, 16)));

        sessions.beginSection("dev-1");
        assertFalse(sessions.onCanvasFrame("dev-1", canvasFrame(32, 32, 16)));
    }

    @Test
    @DisplayName("business.reset 清空主视图")
    void clearRemovesState() {
        sessions.openCanvas("dev-1", 32, 32, 16, 10);
        sessions.clear("dev-1");

        assertEquals(DisplaySessionService.ViewMode.NONE, sessions.modeOf("dev-1"));
        assertTrue(sessions.canvasSpec("dev-1").isEmpty());
    }
}
