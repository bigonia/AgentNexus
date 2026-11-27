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
        PCM_S16LE(2, "pcm_s16le"), LUA_UI(3, "lua_ui"), PNG(4, "png"), JPEG(5, "jpeg");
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
                    || type == Type.PCM_S16LE && (i >= 20 && i <= 24);
            if (!used && bytes[i] != 0) throw new IllegalArgumentException("Nonzero SDR1 reserved bytes");
        }
        if (isImage(type.wireName)) {
            var image = ScreenImageCodec.inspect(payload);
            if (!image.format().equals(type.wireName) || width != image.width() || height != image.height())
                throw new IllegalArgumentException("SDR1 image format/dimensions mismatch");
        } else if (type == Type.LUA_UI) validateLua(payload);
        else if (rate != 22050 || channels != 1 || (payload.length & 1) != 0)
            throw new IllegalArgumentException("Invalid SDR1 PCM metadata");
        return new ValidatedResource(type, bytes.length, sha256(bytes), width, height, 0, 0, rate, channels);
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
