package com.zwbd.agentnexus.sdui.orchestration.contract;

/** Platform text-to-speech capability. Output is PCM s16le, mono, 22050 Hz. */
@FunctionalInterface
public interface TtsProvider {
    byte[] synthesize(String text);
}
