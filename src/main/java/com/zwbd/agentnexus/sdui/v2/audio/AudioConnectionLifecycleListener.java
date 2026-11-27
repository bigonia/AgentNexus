package com.zwbd.agentnexus.sdui.v2.audio;

import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent;
import com.zwbd.agentnexus.sdui.v2.session.DeviceDisconnectedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Ends interrupted audio and archives received uplink data before replacing a connection. */
@Component
public class AudioConnectionLifecycleListener {

    private final AudioStreamService audioStreams;

    public AudioConnectionLifecycleListener(AudioStreamService audioStreams) {
        this.audioStreams = audioStreams;
    }

    @EventListener
    public void onConnectionTakenOver(DeviceConnectionTakenOverEvent event) {
        if (event.previousGeneration() > 0) {
            audioStreams.abort(event.deviceId(), "connection_taken_over");
        }
    }

    @EventListener
    public void onDisconnected(DeviceDisconnectedEvent event) {
        audioStreams.abort(event.deviceId(), "connection_lost");
    }
}
