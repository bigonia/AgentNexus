package com.zwbd.agentnexus.sdui.resource.catalog;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Browser previews decoded from the actual device resource. */
public final class SdrPreviewConverter {
    private SdrPreviewConverter() {}

    public record Preview(byte[] bytes, String mediaType) {}

    public static Preview convert(byte[] resource, SdrResourceCodec.Type type) throws IOException {
        var metadata = SdrResourceCodec.validate(resource, type);
        if (SdrResourceCodec.isImage(type.wireName())) {
            return new Preview(java.util.Arrays.copyOfRange(resource, SdrResourceCodec.HEADER_SIZE, resource.length),
                    type == SdrResourceCodec.Type.PNG ? "image/png" : "image/jpeg");
        }
        if (type == SdrResourceCodec.Type.LUA_UI) {
            return new Preview(java.util.Arrays.copyOfRange(resource, SdrResourceCodec.HEADER_SIZE, resource.length),
                    "text/plain;charset=UTF-8");
        }
        int length = resource.length - SdrResourceCodec.HEADER_SIZE;
        int blockAlign = metadata.channels() * 2;
        ByteBuffer wav = ByteBuffer.allocate(44 + length).order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + length);
        wav.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1);
        wav.putShort((short) metadata.channels()).putInt(metadata.sampleRate());
        wav.putInt(metadata.sampleRate() * blockAlign).putShort((short) blockAlign).putShort((short) 16);
        wav.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(length);
        wav.put(resource, SdrResourceCodec.HEADER_SIZE, length);
        return new Preview(wav.array(), "audio/wav");
    }
}
