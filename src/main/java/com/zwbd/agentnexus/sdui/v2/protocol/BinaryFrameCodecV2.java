package com.zwbd.agentnexus.sdui.v2.protocol;

/**
 * v2 二进制帧编解码器。
 *
 * <p>帧头就是单个首字节类型，其后全部是负载（终端接入指南 §1 / §9）：</p>
 *
 * <pre>
 * byte 0     数据类型，见 {@link BinaryDataType}
 * byte 1..N  负载
 * </pre>
 *
 * <p>旧平台的 8 字节头（magic {@code 0x414E} + version + dataType + 小端 length）与
 * 更早的 16 字节头（{@code 0x5344} + CRC32 + sequence）都不再被接受：它们没有长度字段的对等物，
 * 帧长度即负载长度。</p>
 *
 */
public final class BinaryFrameCodecV2 {

    /** 只含首字节类型的空负载帧长度。 */
    public static final int HEADER_SIZE = 1;

    private BinaryFrameCodecV2() {}

    public static byte[] encode(BinaryDataType dataType, byte[] payload, int maxPayloadBytes) {
        byte[] body = payload != null ? payload : new byte[0];
        if (body.length > maxPayloadBytes) {
            throw new ProtocolException(ProtocolErrors.FRAME_TOO_LARGE,
                    "payload " + body.length + " exceeds limit " + maxPayloadBytes);
        }
        byte[] frame = new byte[HEADER_SIZE + body.length];
        frame[0] = dataType.firstByte();
        System.arraycopy(body, 0, frame, HEADER_SIZE, body.length);
        return frame;
    }

    public static DecodedFrame decode(byte[] frame, int maxPayloadBytes) {
        if (frame == null || frame.length < HEADER_SIZE) {
            throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE, "binary frame is empty");
        }
        BinaryDataType dataType = BinaryDataType.fromCode(frame[0] & 0xFF);
        int length = frame.length - HEADER_SIZE;
        if (length > maxPayloadBytes) {
            throw new ProtocolException(ProtocolErrors.FRAME_TOO_LARGE, "payload length: " + length);
        }
        byte[] payload = new byte[length];
        System.arraycopy(frame, HEADER_SIZE, payload, 0, length);
        return new DecodedFrame(dataType, payload);
    }

    public record DecodedFrame(BinaryDataType dataType, byte[] payload) {}
}
