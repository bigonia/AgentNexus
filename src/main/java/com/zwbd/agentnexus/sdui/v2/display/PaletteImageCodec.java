package com.zwbd.agentnexus.sdui.v2.display;

import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolException;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;

/**
 * 调色板索引矩阵解码与校验。
 *
 * <p>终端接入指南 §6.2 定义 Image 与 Canvas 使用 RGB565 调色板和紧凑索引矩阵，行优先，
 * 每字节内高位优先：</p>
 *
 * <pre>
 * 调色板   ：每项 2 字节，大端序 RGB565，顺序即索引 0..N-1
 * 索引矩阵 ：1/2/4 bits per pixel，行优先，字节内高位在前
 * </pre>
 *
 */
public final class PaletteImageCodec {

    private PaletteImageCodec() {}

    /** 调色板项字节数。 */
    public static final int PALETTE_ENTRY_BYTES = 2;

    /** 每个像素需要的索引位数。 */
    public static int indexBits(int paletteSize) {
        if (paletteSize <= 0) {
            throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE, "palette size must be positive");
        }
        if (paletteSize <= 2) {
            return 1;
        }
        if (paletteSize <= 4) {
            return 2;
        }
        if (paletteSize <= 16) {
            return 4;
        }
        if (paletteSize <= 256) {
            return 8;
        }
        throw new ProtocolException(ProtocolErrors.UNSUPPORTED,
                "palette size " + paletteSize + " exceeds the first-phase 16-color scope");
    }

    /** 解码调色板为 RGB565 数值数组。 */
    public static int[] decodePalette(byte[] raw) {
        if (raw == null || raw.length == 0) {
            throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE, "empty palette");
        }
        if (raw.length % PALETTE_ENTRY_BYTES != 0) {
            throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE,
                    "palette length " + raw.length + " is not a multiple of " + PALETTE_ENTRY_BYTES);
        }
        int count = raw.length / PALETTE_ENTRY_BYTES;
        int[] palette = new int[count];
        for (int i = 0; i < count; i++) {
            int high = raw[i * 2] & 0xFF;
            int low = raw[i * 2 + 1] & 0xFF;
            palette[i] = ((high << 8) | low) & 0xFFFF;
        }
        return palette;
    }

    /** 索引矩阵的期望字节数。 */
    public static int expectedIndexBytes(int pixelCount, int paletteSize) {
        if (pixelCount < 0) {
            throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE, "negative pixel count");
        }
        int bits = indexBits(paletteSize);
        return (int) (((long) pixelCount * bits + 7L) / 8L);
    }

    /** 将行优先像素索引按终端契约的字节内高位优先格式打包。 */
    public static byte[] pack(int[] indices, int paletteSize) {
        if (indices == null) {
            throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE, "index matrix is null");
        }
        int bits = indexBits(paletteSize);
        byte[] packed = new byte[expectedIndexBytes(indices.length, paletteSize)];
        int mask = (1 << bits) - 1;
        for (int pixel = 0; pixel < indices.length; pixel++) {
            int value = indices[pixel];
            if (value < 0 || value >= paletteSize || value > mask) {
                throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE,
                        "pixel " + pixel + " index " + value + " out of palette range " + paletteSize);
            }
            int bitOffset = (pixel * bits) & 0x7;
            int shift = 8 - bits - bitOffset;
            packed[(pixel * bits) >>> 3] |= (byte) (value << shift);
        }
        return packed;
    }

    /** 校验索引矩阵长度，并检查每个索引是否落在调色板范围内。 */
    public static void validateIndexMatrix(byte[] packed, int pixelCount, int paletteSize) {
        int expected = expectedIndexBytes(pixelCount, paletteSize);
        if (packed == null || packed.length != expected) {
            throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE,
                    "index matrix length mismatch: expected " + expected
                            + ", actual " + (packed == null ? 0 : packed.length));
        }
        unpack(packed, pixelCount, paletteSize);
    }

    /** 解包为逐像素索引。用于校验与平台侧自检。 */
    public static int[] unpack(byte[] packed, int pixelCount, int paletteSize) {
        int bits = indexBits(paletteSize);
        int[] indices = new int[pixelCount];
        for (int pixel = 0; pixel < pixelCount; pixel++) {
            int bitPosition = pixel * bits;
            int byteIndex = bitPosition >>> 3;
            if (byteIndex >= packed.length) {
                throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE,
                        "index matrix truncated at pixel " + pixel);
            }
            int shift = 8 - bits - (bitPosition & 0x7);
            int value = ((packed[byteIndex] & 0xFF) >>> shift) & ((1 << bits) - 1);
            if (value >= paletteSize) {
                throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE,
                        "pixel " + pixel + " index " + value + " out of palette range " + paletteSize);
            }
            indices[pixel] = value;
        }
        return indices;
    }
}
