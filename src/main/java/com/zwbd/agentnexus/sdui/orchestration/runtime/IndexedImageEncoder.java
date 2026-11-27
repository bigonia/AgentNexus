package com.zwbd.agentnexus.sdui.orchestration.runtime;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Base64;

/**
 * Converts a PNG/JPEG value into the LCD_085 128×128, 4 bpp indexed frame.
 *
 * <p>公开类型：业务运行时（{@code PlatformStepExecutor}）与 Agent 接入的一次性图片/Canvas
 * 操作共用这一份转换逻辑（AGENT_ACCESS_DESIGN §3.2：显示图片复用既有转换链路）。</p>
 */
public final class IndexedImageEncoder {
    static final int SIZE = 128;
    private static final int MAX_SOURCE_BYTES = 2 * 1024 * 1024;
    private static final int[] PALETTE = palette();

    private IndexedImageEncoder() { }

    public static IndexedFrame encode(Object source) {
        byte[] encoded = bytes(source);
        if (encoded.length == 0 || encoded.length > MAX_SOURCE_BYTES) {
            throw new IllegalArgumentException("图片数据必须为 1～2 MiB 的 PNG/JPEG");
        }
        BufferedImage original;
        try (ImageInputStream stream = ImageIO.createImageInputStream(new ByteArrayInputStream(encoded))) {
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw new IllegalArgumentException("图片值不是可解码的 PNG/JPEG");
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                String format = reader.getFormatName();
                if (!"png".equalsIgnoreCase(format) && !"jpeg".equalsIgnoreCase(format)) {
                    throw new IllegalArgumentException("仅支持 PNG/JPEG 图片");
                }
                if ((long) reader.getWidth(0) * reader.getHeight(0) > 16_000_000L) {
                    throw new IllegalArgumentException("图片像素数不能超过 1600 万");
                }
                original = reader.read(0);
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("图片解码失败", e);
        }
        if (original == null || original.getWidth() <= 0 || original.getHeight() <= 0) {
            throw new IllegalArgumentException("图片值不是可解码的 PNG/JPEG");
        }
        BufferedImage scaled = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = scaled.createGraphics();
        try {
            graphics.setColor(Color.BLACK);
            graphics.fillRect(0, 0, SIZE, SIZE);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            double scale = Math.min((double) SIZE / original.getWidth(), (double) SIZE / original.getHeight());
            int width = Math.max(1, (int) Math.round(original.getWidth() * scale));
            int height = Math.max(1, (int) Math.round(original.getHeight() * scale));
            graphics.drawImage(original, (SIZE - width) / 2, (SIZE - height) / 2, width, height, null);
        } finally {
            graphics.dispose();
        }
        byte[] frame = new byte[SIZE * SIZE / 2];
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE; x++) {
                int rgb = scaled.getRGB(x, y);
                int index = (((rgb >>> 16) & 0xff) >>> 6) << 2
                        | (((rgb >>> 8) & 0xff) >>> 7) << 1
                        | ((rgb & 0xff) >>> 7);
                int pixel = y * SIZE + x;
                frame[pixel / 2] |= (byte) (index << (pixel % 2 == 0 ? 4 : 0));
            }
        }
        return new IndexedFrame(SIZE, SIZE, PALETTE.clone(), frame);
    }

    private static byte[] bytes(Object source) {
        if (source instanceof byte[] raw) return raw;
        if (!(source instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException("图片值必须是 PNG/JPEG 字节或 base64 数据");
        }
        if (text.startsWith("data:") && !text.contains(";base64,")) {
            throw new IllegalArgumentException("图片 data URI 必须使用 base64 编码");
        }
        String base64 = text.startsWith("data:") ? text.substring(text.indexOf(',') + 1) : text;
        if (base64.length() > (MAX_SOURCE_BYTES + 2) * 4 / 3 + 4) {
            throw new IllegalArgumentException("图片数据不能超过 2 MiB");
        }
        try {
            return Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("图片 base64 无效", error);
        }
    }

    private static int[] palette() {
        int[] colors = new int[16];
        for (int index = 0; index < colors.length; index++) {
            int red = ((index >>> 2) & 3) * 255 / 3;
            int green = ((index >>> 1) & 1) * 255;
            int blue = (index & 1) * 255;
            colors[index] = ((red >>> 3) << 11) | ((green >>> 2) << 5) | (blue >>> 3);
        }
        return colors;
    }

    public record IndexedFrame(int width, int height, int[] palette, byte[] bytes) { }
}
