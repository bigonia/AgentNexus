package com.zwbd.agentnexus.sdui.service.audio;

/** Platform TTS provider. Output is PCM s16le, mono, 22050 Hz. */
@FunctionalInterface
public interface TtsProvider {
    byte[] synthesize(String text);
}
