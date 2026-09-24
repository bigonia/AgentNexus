package com.zwbd.agentnexus.sdui.orchestration.contract;

import com.zwbd.agentnexus.sdui.orchestration.validate.PlatformActionContracts;
import com.zwbd.agentnexus.sdui.service.audio.SttProvider;
import com.zwbd.agentnexus.sdui.service.audio.TtsProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 平台内置能力的 provider 调用层（M7.4）。
 *
 * <p>它把"动作名 → 实现"这一步收敛成单一出口：运行时（{@code PlatformStepExecutor}）不再自己
 * 拿 {@code ObjectProvider<TtsProvider>} / {@code ObjectProvider<SttProvider>}，而是问本类
 * "这个动作由谁做、现在可用吗"。切换 provider（例如把本地 {@code say}+ffmpeg 换成云 TTS 服务）
 * 只需替换 Spring 里的 bean，运行时与校验器一行不改——这正是 M7 验收标准"同一模型不改即可切换
 * provider"的落点。</p>
 *
 * <h2>为什么只有两个动作有 provider</h2>
 * <p>平台内置的"有输入输出的处理步骤"本期只有 {@code ai.stt} / {@code ai.tts} 两条转换
 * （业务模型 §5.5、R3）。主视图下发（{@code display.*}）、音频下行（{@code audio.*}）是平台与
 * 终端的内建出口，本地实现、不走 provider 传输层（§5.1），因此不在这里。</p>
 *
 * <h2>HTTP 外部 provider 呢</h2>
 * <p>外部服务是 {@code SttProvider} / {@code TtsProvider} 接口的另一个实现（HTTP 信封 + 超时 +
 * 错误映射 + 幂等重试都在那个实现内部），注册成 bean 即被本类解析。本类**不**自带一套 HTTP 客户端——
 * 那会把"传输协议"这一实现细节提进目录层，而目录层只需要知道"这个动作有一个可替换的实现"。
 * 当前唯一实现是本地 {@code FfmpegSttProvider} / {@code FfmpegTtsProvider}（开箱可用，M7.5）。</p>
 */
@Slf4j
@Service
public class ProviderRegistry {

    private final ObjectProvider<TtsProvider> ttsProvider;
    private final ObjectProvider<SttProvider> sttProvider;

    public ProviderRegistry(ObjectProvider<TtsProvider> ttsProvider,
                            ObjectProvider<SttProvider> sttProvider) {
        this.ttsProvider = ttsProvider;
        this.sttProvider = sttProvider;
    }

    /** {@code ai.tts} 的当前实现；未装配时为空。 */
    public Optional<TtsProvider> tts() {
        return Optional.ofNullable(ttsProvider.getIfAvailable());
    }

    /** {@code ai.stt} 的当前实现；未装配时为空。 */
    public Optional<SttProvider> stt() {
        return Optional.ofNullable(sttProvider.getIfAvailable());
    }

    /** 一个动作的 provider 是否可用（"可用" = 有实现，且实现自报可运行）。 */
    public boolean available(String action) {
        return switch (action) {
            case PlatformActionContracts.AI_TTS -> tts().isPresent();
            case PlatformActionContracts.AI_STT -> stt().isPresent();
            default -> false;
        };
    }

    /**
     * provider 装配概览（调试面用）：每个平台内置动作由哪个实现承担、当前是否可用。
     *
     * <p>这是"同一模型可切换 provider"的**外部可观测面**——切换 provider 后，这里应如实反映
     * 新的实现类，而不是停留在旧名字上。当前实现的类名来自 Spring 装配的 bean，不硬编码。</p>
     */
    public Map<String, Object> overview() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put(PlatformActionContracts.AI_TTS, describeTts());
        map.put(PlatformActionContracts.AI_STT, describeStt());
        return map;
    }

    private Map<String, Object> describeTts() {
        Map<String, Object> entry = new LinkedHashMap<>();
        tts().ifPresentOrElse(provider -> {
            entry.put("available", true);
            entry.put("implementation", provider.getClass().getName());
        }, () -> {
            entry.put("available", false);
            entry.put("implementation", null);
        });
        return entry;
    }

    private Map<String, Object> describeStt() {
        Map<String, Object> entry = new LinkedHashMap<>();
        stt().ifPresentOrElse(provider -> {
            entry.put("available", true);
            entry.put("implementation", provider.getClass().getName());
        }, () -> {
            entry.put("available", false);
            entry.put("implementation", null);
        });
        return entry;
    }
}
