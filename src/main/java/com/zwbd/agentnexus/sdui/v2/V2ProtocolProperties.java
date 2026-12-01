package com.zwbd.agentnexus.sdui.v2;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * v2 协议的可配置上限与超时。
 *
 * <p>04_PROTOCOL_MODEL.md §8 只给出"缓冲、队列和对象大小必须有明确上限"的原则，
 * 未给出具体数值。这里集中成配置项，便于终端升级后一次性对齐（缺口 G4 / G6）。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "sdui.v2")
public class V2ProtocolProperties {

    /** 平台请求的默认超时（毫秒）。按请求名可覆写。 */
    private long requestTimeoutMs = 10_000L;

    /** 停止录音等待确认超时后的最大重试次数；0 表示关闭。 */
    private int audioCaptureStopRetries = 2;

    /** 设备清理业务状态的最长等待时间（毫秒）；reset 会同步停止多类运行中任务。 */
    private long businessResetTimeoutMs = 30_000L;

    /** 二进制单帧 payload 上限（字节）。 */
    private int maxBinaryFrameBytes = 8_192;

    /** LCD085 单条 WebSocket Text/Binary 消息上限（字节），包括 Binary 类型头。 */
    private int maxMessageBytes = 9_216;

    /** 单设备控制消息出站队列上限（条）。 */
    private int maxControlQueue = 256;

    /**
     * Schema 分片按窗口拉取：一个 {@code device.schema.get} 允许终端连发的分片数。
     *
     * <p>取小值是为了让内存紧张的终端不必把整份 Schema 排进自己的发送队列：
     * 一次只发这一窗，平台收完再要下一窗。</p>
     */
    private int schemaWindowChunks = 2;

    /**
     * 单个 Schema 分片窗口的等待上限（毫秒）。
     *
     * <p>窗口完成以分片到齐为准，这里只兜底"终端一直不发片"；公网隧道慢时留出余量。</p>
     */
    private long schemaWindowTimeoutMs = 30_000L;

    /** 单份业务配置允许的规则组（scene）数量上限。终端接入指南 §5.1：最多 8 个。 */
    private int maxScenes = 8;

    /** 单个规则组允许的绑定数量上限。终端接入指南 §5.1：最多 16 个。 */
    private int maxBindingsPerScene = 16;

    /** 单条绑定允许的 Response 数量上限。终端接入指南 §5.1：最多 4 个。 */
    private int maxResponsesPerBinding = 4;

    /** {@code scene.id} 的最大字节数。终端接入指南 §5.1：1～31 bytes，按 UTF-8 计。 */
    private int maxSceneIdBytes = 31;

    /** token 最大长度（字节）。01§4「有长度上限」，终端侧对上报 token 声明为 95 bytes。 */
    private int maxTokenLength = 95;

    /** 平台侧音频接收超时（毫秒），超时后标记异常终止。 */
    private long audioReceiveTimeoutMs = 15_000L;

    /** 单设备单次上行 PCM 接收上限；超限按 buffer_full 收敛并保留已收部分。 */
    private long maxUplinkAudioBytes = 2L * 1024 * 1024;

    /**
     * 设备任务跑道的条数。
     *
     * <p>由设备消息触发的重活（平台续接：TTS、音频下行）不能跑在连接的读线程上，否则该设备后续的
     * 入站消息无人读取，续接里等的那条回包永远到不了。见 {@code DeviceTaskExecutor}。</p>
     */
    private int deviceTaskStripes = 4;

    /** 每条跑道的待执行队列深度。超限如实丢弃并记 WARN，不做无限缓存。 */
    private int deviceTaskQueueDepth = 64;

    /** 单设备外部业务触发的最大排队数（不含当前执行中的一个）。 */
    private int externalTriggerQueueDepth = 32;

    /** 外部触发等待终端首个报告的时限（秒）。 */
    private long externalTriggerContinuationTimeoutSeconds = 120L;

    /** 外部触发等待终端上报超时后，继续接受迟到上报的宽限期（毫秒）。 */
    private long externalTriggerLateReportGraceMs = 120_000L;

    /** Binary payload 既受自身限制，也必须给消息总上限里的类型头留一个字节。 */
    public int maxBinaryPayloadBytes() {
        return Math.max(0, Math.min(maxBinaryFrameBytes, maxMessageBytes - 1));
    }
}
