package com.zwbd.agentnexus.sdui.service.audio;

/** Platform STT provider. */
@FunctionalInterface
public interface SttProvider {
    String transcribe(byte[] audioBytes, String inputFormat);
}
