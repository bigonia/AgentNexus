package com.zwbd.agentnexus.sdui.v2.protocol;

/**
 * v2 二进制数据类型（首字节）。
 *
 * <p>取值固定为终端接入指南 §9「Binary 类型表」，不再由平台自定：</p>
 *
 * <pre>
 * 0x11  终端 → 平台  录音 PCM
 * 0x12  平台 → 终端  播放 PCM
 * 0x21  平台 → 终端  PNG/JPEG 文件分块（transfer_id、offset、length、payload）
 * 0x22  平台 → 终端  一帧 Canvas 索引像素
 * 0x31  终端 → 平台  Schema 类型、序号与 JSON 分片
 * 0x41  平台 → 终端  SD 资源块
 * </pre>
 *
 * <p>音频按方向分成两个类型：终端用不同首字节区分上行与下行，平台也必须如此，
 * 否则无法判断收到的 PCM 属于录音还是回环。</p>
 */
public enum BinaryDataType {

    /** 录音 PCM，终端 → 平台。 */
    AUDIO_UPLINK(0x11),

    /** 播放 PCM，平台 → 终端。 */
    AUDIO_DOWNLINK(0x12),

    /** PNG/JPEG 文件分块（transfer_id、offset、length、payload）（调色板索引矩阵）。 */
    IMAGE(0x21),

    /** 一帧 Canvas 索引像素。 */
    CANVAS(0x22),

    /** 能力 Schema 分片（终端 → 平台）。 */
    SCHEMA_CHUNK(0x31),

    /** SD resource block (platform to terminal only). */
    SD_RESOURCE_BLOCK(0x41),

    /** Device resource reads, terminal to platform. */
    SD_RESOURCE_READ_BLOCK(0x42);

    private final int code;

    BinaryDataType(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    /** Whether this binary type is valid from the terminal to the platform. */
    public boolean isTerminalUplink() {
        return this == AUDIO_UPLINK || this == SCHEMA_CHUNK || this == SD_RESOURCE_READ_BLOCK;
    }

    /** 首字节取值，便于日志与断言。 */
    public byte firstByte() {
        return (byte) code;
    }

    /**
     * 未知类型是终端的正常演进路径，调用方应记录后丢弃，不能当作通用文件处理
     * （接入指南 §9）。
     */
    public static BinaryDataType fromCode(int code) {
        for (BinaryDataType type : values()) {
            if (type.code == code) {
                return type;
            }
        }
        throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE, "unknown binary data type: " + code);
    }
}
