package com.zwbd.agentnexus.sdui.v2.transport.sink;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.transport.V2Contexts;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

import com.zwbd.agentnexus.sdui.v2.audio.AudioStreamLifecycleListener;

import java.util.List;

class AudioLifecycleEventSinkTest {

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void onlyUplinkLifecycleIsForwardedToAudioConsumer() throws Exception {
        AudioUplinkConsumer consumer = mock(AudioUplinkConsumer.class);
        AudioStreamLifecycleListener lifecycle = mock(AudioStreamLifecycleListener.class);
        AudioLifecycleEventSink sink = new AudioLifecycleEventSink(
                new AudioStreamService(new V2ProtocolProperties(), List.of(lifecycle)), consumer);

        sink.onEvent(event(V2Names.AUDIO_START, "{\"direction\":\"upload\"}"));
        sink.onEvent(event(V2Names.AUDIO_STOP, "{}"));

        verify(consumer).onStreamStarted("dev-1");
        verify(lifecycle).onStreamEnded(eq("dev-1"), any());
    }

    @Test
    void downlinkStopDoesNotCompleteAnUplinkRecording() throws Exception {
        AudioUplinkConsumer consumer = mock(AudioUplinkConsumer.class);
        AudioStreamLifecycleListener lifecycle = mock(AudioStreamLifecycleListener.class);
        AudioLifecycleEventSink sink = new AudioLifecycleEventSink(
                new AudioStreamService(new V2ProtocolProperties(), List.of(lifecycle)), consumer);

        sink.onEvent(event(V2Names.AUDIO_START, "{\"direction\":\"downlink\"}"));
        sink.onEvent(event(V2Names.AUDIO_STOP, "{}"));

        verify(consumer, never()).onStreamStarted("dev-1");
        verify(lifecycle).onStreamEnded(eq("dev-1"), any());
    }

    private V2Contexts.EventContext event(String name, String body) throws Exception {
        return new V2Contexts.EventContext("dev-1", 1L, name, json.readTree(body));
    }
}
