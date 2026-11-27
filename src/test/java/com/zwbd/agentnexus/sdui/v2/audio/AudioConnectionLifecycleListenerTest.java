package com.zwbd.agentnexus.sdui.v2.audio;

import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent;
import com.zwbd.agentnexus.sdui.v2.session.DeviceDisconnectedEvent;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class AudioConnectionLifecycleListenerTest {

    private final AudioStreamService audioStreams = mock(AudioStreamService.class);
    private final AudioConnectionLifecycleListener listener = new AudioConnectionLifecycleListener(audioStreams);

    @Test
    void firstConnectionDoesNotEndAudioState() {
        listener.onConnectionTakenOver(new DeviceConnectionTakenOverEvent("device-1", 0, 1));

        verify(audioStreams, never()).clearAll("device-1");
        verify(audioStreams, never()).abort("device-1", "connection_taken_over");
    }

    @Test
    void takeoverAndCurrentDisconnectEndAudioWithoutDiscardingIt() {
        listener.onConnectionTakenOver(new DeviceConnectionTakenOverEvent("device-1", 1, 2));
        listener.onDisconnected(new DeviceDisconnectedEvent("device-1"));

        verify(audioStreams).abort("device-1", "connection_taken_over");
        verify(audioStreams).abort("device-1", "connection_lost");
        verify(audioStreams, never()).clearAll("device-1");
    }
}
