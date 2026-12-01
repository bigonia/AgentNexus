package com.zwbd.agentnexus.sdui.resource.catalog;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;

/** Current SDR1 format. Ordinary images are PNG/JPEG; Lua contains UTF-8 source. */
public final class SdrResourceCodec {
    public static final int HEADER_SIZE = 64;
    public static final int MAX_RESOURCE_BYTES = 8 * 1024 * 1024;
    public enum Type {
        PCM_S16LE(2, "pcm_s16le"), LUA_UI(3, "lua_ui"), PNG(4, "png"), JPEG(5, "jpeg"),
        RGB_SEQUENCE(6, "rgb_sequence");
        private final int code;
        private final String wireName;
        Type(int code, String name) { this.code = code; this.wireName = name; }
        public int code() { return code; }
        public String wireName() { return wireName; }
        public static Type fromWireName(String name) {
            for (Type type : values()) if (type.wireName.equals(name)) return type;
            throw new IllegalArgumentException("Unsupported resource type: " + name);
        }
    }
    public record ValidatedResource(Type type, long size, String sha256, int width, int height,
                                    int bitsPerIndex, int paletteEntries, int sampleRate, int channels) {}
    private SdrResourceCodec() {}

    public static boolean isImage(Object type) { return "png".equals(type) || "jpeg".equals(type); }

    public static byte[] encodeImage(byte[] file) {
        var image = ScreenImageCodec.inspect(file);
        ByteBuffer bytes = header(Type.fromWireName(image.format()), file.length);
        bytes.putShort(12, (short) image.width()).putShort(14, (short) image.height());
        bytes.position(HEADER_SIZE); bytes.put(file);
        return bytes.array();
    }

    public static byte[] encodeLua(byte[] source) {
        validateLua(source);
        ByteBuffer bytes = header(Type.LUA_UI, source.length);
        bytes.position(HEADER_SIZE); bytes.put(source);
        return bytes.array();
    }

    public static byte[] encodePcm(byte[] pcm) {
        if (pcm == null || pcm.length == 0 || (pcm.length & 1) != 0)
            throw new IllegalArgumentException("PCM must contain complete 16-bit samples");
        ByteBuffer bytes = header(Type.PCM_S16LE, pcm.length);
        bytes.putInt(20, 22050).put(24, (byte) 1);
        bytes.position(HEADER_SIZE); bytes.put(pcm);
        return bytes.array();
    }

    /** 灯效序列：头 12 帧数、14 像素数、15 亮度、16 repeat、18 end_action；帧为 duration_ms + RGB888。 */
    public static final int RGB_SEQUENCE_MAX_FRAMES = 64;
    public static final int RGB_SEQUENCE_MAX_PIXELS = 8;
    public static final int RGB_SEQUENCE_MIN_FRAME_MS = 20;
    public static final int RGB_SEQUENCE_MAX_FRAME_MS = 60000;

    public static byte[] encodeRgbSequence(java.util.List<?> frames, int brightness, int repeat, String endAction) {
        if (frames == null || frames.isEmpty() || frames.size() > RGB_SEQUENCE_MAX_FRAMES)
            throw new IllegalArgumentException("灯效帧数必须为 1～" + RGB_SEQUENCE_MAX_FRAMES);
        if (brightness < 0 || brightness > 100) throw new IllegalArgumentException("灯效亮度必须为 0～100");
        if (repeat < 0 || repeat > 65535) throw new IllegalArgumentException("灯效循环次数必须为 0～65535");
        if (endAction != null && !java.util.Set.of("hold", "off").contains(endAction))
            throw new IllegalArgumentException("灯效结束动作必须是 hold 或 off");
        int pixels = -1;
        int payload = 0;
        for (Object raw : frames) {
            if (!(raw instanceof java.util.Map<?, ?> frame)) throw new IllegalArgumentException("灯效帧必须是对象");
            Object rgb = frame.get("pixels");
            if (!(rgb instanceof java.util.List<?> colors) || colors.isEmpty()
                    || colors.size() > RGB_SEQUENCE_MAX_PIXELS)
                throw new IllegalArgumentException("灯效每帧像素必须为 1～" + RGB_SEQUENCE_MAX_PIXELS);
            if (pixels < 0) pixels = colors.size();
            else if (pixels != colors.size()) throw new IllegalArgumentException("灯效每帧像素数必须一致");
            Object duration = frame.get("duration_ms");
            if (!(duration instanceof Number number)) throw new IllegalArgumentException("灯效帧缺少 duration_ms");
            int millis = number.intValue();
            if (millis < RGB_SEQUENCE_MIN_FRAME_MS || millis > RGB_SEQUENCE_MAX_FRAME_MS)
                throw new IllegalArgumentException("灯效每帧时长必须为 " + RGB_SEQUENCE_MIN_FRAME_MS
                        + "～" + RGB_SEQUENCE_MAX_FRAME_MS + " 毫秒");
            payload += 4 + 3 * pixels;
        }
        ByteBuffer bytes = header(Type.RGB_SEQUENCE, payload);
        bytes.putShort(12, (short) frames.size())
                .put(14, (byte) pixels)
                .put(15, (byte) brightness)
                .putShort(16, (short) repeat)
                .put(18, (byte) ("off".equals(endAction) ? 1 : 0));
        bytes.position(HEADER_SIZE);
        for (Object raw : frames) {
            java.util.Map<?, ?> frame = (java.util.Map<?, ?>) raw;
            bytes.putInt(((Number) frame.get("duration_ms")).intValue());
            for (Object color : (java.util.List<?>) frame.get("pixels"))
                bytes.put(parseColor(color));
        }
        return bytes.array();
    }

    private static byte[] parseColor(Object value) {
        if (!(value instanceof String text) || !text.matches("#[0-9a-fA-F]{6}"))
            throw new IllegalArgumentException("灯效像素必须是 #RRGGBB");
        return new byte[]{(byte) Integer.parseInt(text.substring(1, 3), 16),
                (byte) Integer.parseInt(text.substring(3, 5), 16),
                (byte) Integer.parseInt(text.substring(5, 7), 16)};
    }

    public static ValidatedResource validate(byte[] bytes, Type expected) {
        if (bytes == null || bytes.length <= HEADER_SIZE || bytes.length > MAX_RESOURCE_BYTES)
            throw new IllegalArgumentException("Invalid SDR1 file size");
        ByteBuffer h = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if (h.getInt(0) != 0x31524453 || bytes[4] != 1 || Short.toUnsignedInt(h.getShort(6)) != HEADER_SIZE)
            throw new IllegalArgumentException("Invalid SDR1 magic, version or header size");
        Type type = Arrays.stream(Type.values()).filter(t -> t.code == (bytes[5] & 255)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unsupported SDR1 type"));
        if (expected != null && expected != type) throw new IllegalArgumentException("SDR1 type mismatch");
        if (Integer.toUnsignedLong(h.getInt(8)) != bytes.length - HEADER_SIZE)
            throw new IllegalArgumentException("SDR1 payload length mismatch");
        int width = Short.toUnsignedInt(h.getShort(12)), height = Short.toUnsignedInt(h.getShort(14));
        int rate = h.getInt(20), channels = bytes[24] & 255;
        byte[] payload = Arrays.copyOfRange(bytes, HEADER_SIZE, bytes.length);
        for (int i = 12; i < HEADER_SIZE; i++) {
            boolean used = isImage(type.wireName) && i < 16
                    || type == Type.PCM_S16LE && (i >= 20 && i <= 24)
                    || type == Type.RGB_SEQUENCE && i >= 12 && i <= 18;
            if (!used && bytes[i] != 0) throw new IllegalArgumentException("Nonzero SDR1 reserved bytes");
        }
        if (isImage(type.wireName)) {
            var image = ScreenImageCodec.inspect(payload);
            if (!image.format().equals(type.wireName) || width != image.width() || height != image.height())
                throw new IllegalArgumentException("SDR1 image format/dimensions mismatch");
        } else if (type == Type.LUA_UI) validateLua(payload);
        else if (type == Type.RGB_SEQUENCE) validateRgbSequence(width, bytes[14] & 255, bytes[15] & 255, payload);
        else if (rate != 22050 || channels != 1 || (payload.length & 1) != 0)
            throw new IllegalArgumentException("Invalid SDR1 PCM metadata");
        return new ValidatedResource(type, bytes.length, sha256(bytes), width, height, 0, 0, rate, channels);
    }

    /** 灯效序列按帧数 ×（时长 + RGB888）校验，帧数取自偏移 12、像素数取自偏移 14、亮度取自偏移 15。 */
    private static void validateRgbSequence(int frameCount, int pixels, int brightness, byte[] payload) {
        if (frameCount < 1 || frameCount > RGB_SEQUENCE_MAX_FRAMES)
            throw new IllegalArgumentException("SDR1 rgb_sequence frame count out of range");
        if (pixels < 1 || pixels > RGB_SEQUENCE_MAX_PIXELS)
            throw new IllegalArgumentException("SDR1 rgb_sequence pixel count out of range");
        if (brightness > 100) throw new IllegalArgumentException("SDR1 rgb_sequence brightness out of range");
        if (payload.length != frameCount * (4 + 3 * pixels))
            throw new IllegalArgumentException("SDR1 rgb_sequence payload does not match frame layout");
        ByteBuffer body = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < frameCount; i++) {
            int millis = body.getInt();
            if (millis < RGB_SEQUENCE_MIN_FRAME_MS || millis > RGB_SEQUENCE_MAX_FRAME_MS)
                throw new IllegalArgumentException("SDR1 rgb_sequence frame duration out of range");
            body.position(body.position() + 3 * pixels);
        }
    }

    public static ValidatedResource validate(Path path, Type expected) throws java.io.IOException {
        long size = Files.size(path);
        if (size <= HEADER_SIZE || size > MAX_RESOURCE_BYTES) throw new IllegalArgumentException("Invalid SDR1 file size");
        return validate(Files.readAllBytes(path), expected);
    }

    private static void validateLua(byte[] source) {
        if (source == null || source.length == 0 || source.length > 65536)
            throw new IllegalArgumentException("Lua source must contain 1–65536 bytes");
        for (byte value : source) if (value == 0) throw new IllegalArgumentException("Lua source must not contain NUL");
        if (source.length >= 4 && source[0] == 27 && source[1] == 'L' && source[2] == 'u' && source[3] == 'a')
            throw new IllegalArgumentException("Lua bytecode is not supported");
        try { StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(source)); }
        catch (java.nio.charset.CharacterCodingException error) { throw new IllegalArgumentException("Lua source must be UTF-8", error); }
    }

    private static ByteBuffer header(Type type, int length) {
        if (length < 1 || length > MAX_RESOURCE_BYTES - HEADER_SIZE) throw new IllegalArgumentException("SDR1 payload too large");
        ByteBuffer bytes = ByteBuffer.allocate(HEADER_SIZE + length).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(0x31524453).put((byte) 1).put((byte) type.code).putShort((short) HEADER_SIZE).putInt(length);
        return bytes;
    }
    private static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }
}
