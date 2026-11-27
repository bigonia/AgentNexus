package com.zwbd.agentnexus.sdui.orchestration.contract;

/** Platform speech-to-text capability used by orchestration steps. */
@FunctionalInterface
public interface SttProvider {
    String transcribe(byte[] audioBytes, String inputFormat);
}
