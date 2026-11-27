package com.zwbd.agentnexus.sdui.v2.protocol;

import java.util.HexFormat;
import java.util.regex.Pattern;

/** Encodes the SD block payload. The generic binary codec adds the 0x41 type byte. */
public final class SdResourceBlockCodec {
    public static final int TRANSFER_ID_BYTES = 16;
    public static final int METADATA_BYTES = 22;
    public static final int MAX_DATA_BYTES = 4096;
    private static final Pattern TRANSFER_ID = Pattern.compile("[0-9a-f]{32}");

    private SdResourceBlockCodec() {}

    public static byte[] encode(String transferId, long offset, byte[] data) {
        if (transferId == null || !TRANSFER_ID.matcher(transferId).matches()) {
            throw new IllegalArgumentException("transferId must be 32 lowercase hexadecimal characters");
        }
        if (offset < 0 || offset > 0xffff_ffffL) {
            throw new IllegalArgumentException("offset must be an unsigned 32-bit integer");
        }
        if (data == null || data.length < 1 || data.length > MAX_DATA_BYTES) {
            throw new IllegalArgumentException("SD block data length must be between 1 and 4096 bytes");
        }
        byte[] result = new byte[METADATA_BYTES + data.length];
        byte[] id = HexFormat.of().parseHex(transferId);
        System.arraycopy(id, 0, result, 0, TRANSFER_ID_BYTES);
        putLe32(result, 16, offset);
        result[20] = (byte) (data.length & 0xff);
        result[21] = (byte) ((data.length >>> 8) & 0xff);
        System.arraycopy(data, 0, result, METADATA_BYTES, data.length);
        return result;
    }

    private static void putLe32(byte[] target, int index, long value) {
        for (int i = 0; i < 4; i++) target[index + i] = (byte) ((value >>> (8 * i)) & 0xff);
    }
}
