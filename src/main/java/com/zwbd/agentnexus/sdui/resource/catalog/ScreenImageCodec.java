package com.zwbd.agentnexus.sdui.resource.catalog;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;

/** Ordinary images retain full color; indexed encoding belongs exclusively to Canvas. */
public final class ScreenImageCodec {
    public static final int MAX_BYTES = 1048576;
    public record Image(String format, int width, int height, byte[] bytes) {}
    private ScreenImageCodec() {}

    public static Image inspect(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_BYTES)
            throw new IllegalArgumentException("图片文件必须为 1–1048576 字节");
        BufferedImage image = decode(bytes, 512L * 512, 512);
        String format = format(bytes);
        if (image.getWidth() > 512 || image.getHeight() > 512)
            throw new IllegalArgumentException("图片单边最多 512 像素");
        if (format.equals("png") && (bytes[24] & 255) == 16)
            throw new IllegalArgumentException("不支持 16-bit PNG");
        if (image.getColorModel().hasAlpha()) {
            for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++)
                if ((image.getRGB(x, y) >>> 24) != 255)
                    throw new IllegalArgumentException("图片包含透明像素，请先合成背景");
        }
        return new Image(format, image.getWidth(), image.getHeight(), bytes.clone());
    }

    public static Image prepare(Object source, int width, int height) {
        if (width < 1 || height < 1 || width > 512 || height > 512)
            throw new IllegalArgumentException("屏幕尺寸必须为 1–512 像素");
        BufferedImage original = decode(sourceBytes(source), 16_000_000, Integer.MAX_VALUE);
        BufferedImage canvas = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var graphics = canvas.createGraphics();
        try {
            graphics.setColor(Color.WHITE); graphics.fillRect(0, 0, width, height);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            double scale = Math.min((double) width / original.getWidth(), (double) height / original.getHeight());
            int w = Math.max(1, (int) Math.round(original.getWidth() * scale));
            int h = Math.max(1, (int) Math.round(original.getHeight() * scale));
            graphics.drawImage(original, (width - w) / 2, (height - h) / 2, w, h, null);
        } finally { graphics.dispose(); }
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            if (!ImageIO.write(canvas, "png", output)) throw new IOException("PNG encoder unavailable");
            return inspect(output.toByteArray());
        } catch (IOException error) { throw new IllegalArgumentException("图片编码失败", error); }
    }

    public static byte[] sourceBytes(Object source) {
        byte[] bytes;
        if (source instanceof byte[] raw) bytes = raw;
        else if (source instanceof String text) {
            String value = text.startsWith("data:") && text.contains(";base64,")
                    ? text.substring(text.indexOf(',') + 1) : text;
            if (value.length() > 24 * 1024 * 1024) throw new IllegalArgumentException("图片输入过大");
            try { bytes = Base64.getDecoder().decode(value); }
            catch (IllegalArgumentException error) { throw new IllegalArgumentException("图片 base64 无效", error); }
        } else throw new IllegalArgumentException("图片必须为 PNG/JPEG 字节或 base64");
        if (bytes.length == 0 || bytes.length > 16 * 1024 * 1024)
            throw new IllegalArgumentException("图片源文件必须为 1–16 MiB");
        return bytes;
    }

    private static String format(byte[] bytes) {
        if (bytes.length >= 33 && bytes[0] == (byte) 137 && bytes[1] == 80 && bytes[2] == 78 && bytes[3] == 71)
            return "png";
        if (bytes.length >= 3 && bytes[0] == (byte) 255 && bytes[1] == (byte) 216 && bytes[2] == (byte) 255)
            return "jpeg";
        throw new IllegalArgumentException("仅支持静态 PNG/JPEG");
    }

    private static BufferedImage decode(byte[] bytes, long maxPixels, int maxSide) {
        format(bytes);
        // APNG is outside the static-image contract.
        if (bytes[0] == (byte) 137) {
            for (int at = 8; at + 12 <= bytes.length;) {
                long length = Integer.toUnsignedLong(java.nio.ByteBuffer.wrap(bytes, at, 4).getInt());
                if (length > bytes.length - at - 12L) throw new IllegalArgumentException("PNG 分块损坏");
                String name = new String(bytes, at + 4, 4, java.nio.charset.StandardCharsets.US_ASCII);
                if (name.equals("acTL")) throw new IllegalArgumentException("不支持动画 PNG");
                at += (int) length + 12;
            }
        }
        try (ImageInputStream stream = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw new IllegalArgumentException("图片无法解码");
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (w < 1 || h < 1 || (long) w * h > maxPixels || w > maxSide || h > maxSide)
                    throw new IllegalArgumentException("图片尺寸超出处理上限");
                BufferedImage image = reader.read(0);
                if (image == null) throw new IllegalArgumentException("图片无法解码");
                return image;
            } finally { reader.dispose(); }
        } catch (IOException error) { throw new IllegalArgumentException("图片解码失败", error); }
    }
}
