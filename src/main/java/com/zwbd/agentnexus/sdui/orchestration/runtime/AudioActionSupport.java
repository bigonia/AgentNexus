package com.zwbd.agentnexus.sdui.orchestration.runtime;

import com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts;
import com.zwbd.agentnexus.sdui.orchestration.contract.ProviderRegistry;
import java.io.ByteArrayOutputStream;

/** Audio processing shared by business actions and interactive debugging. */
public final class AudioActionSupport {
    private AudioActionSupport() { }

    public record Transcript(String text, String error) { }

    public static Transcript transcribe(ProviderRegistry providers, FlowRuntimePorts.AudioPayload audio) {
        var provider = providers.stt().orElse(null);
        if (provider == null) return new Transcript(null, "未配置 STT 引擎");
        try {
            String text = provider.transcribe(audio.pcm(), "pcm");
            return text == null || text.isBlank() ? new Transcript(null, "未识别到文字")
                    : new Transcript(text, null);
        } catch (RuntimeException failure) {
            return new Transcript(null, "识别失败：" + failure.getMessage());
        }
    }

    public static byte[] tone(String name) {
        int[][] notes = switch (name) {
            case "short" -> new int[][]{{880, 180}};
            case "double" -> new int[][]{{660, 130}, {0, 70}, {880, 160}};
            case "low" -> new int[][]{{440, 240}};
            default -> throw new IllegalArgumentException("未知提示音类型");
        };
        ByteArrayOutputStream pcm = new ByteArrayOutputStream();
        for (int[] note : notes) {
            int samples = 22050 * note[1] / 1000;
            for (int i = 0; i < samples; i++) {
                double envelope = Math.min(1.0, Math.min(i / 220.0, (samples - i) / 220.0));
                short sample = (short) (Math.sin(2.0 * Math.PI * note[0] * i / 22050.0)
                        * 5000 * Math.max(0, envelope));
                pcm.write(sample & 0xff);
                pcm.write((sample >>> 8) & 0xff);
            }
        }
        // Keep very short tones above 300 ms on the wire so terminal playback
        // buffering can start before end-of-stream. Preserve the audible duration.
        int minimumStreamBytes = 22050 * 300 / 1000 * 2;
        if (pcm.size() < minimumStreamBytes) {
            pcm.writeBytes(new byte[minimumStreamBytes - pcm.size()]);
        }
        return pcm.toByteArray();
    }
}
