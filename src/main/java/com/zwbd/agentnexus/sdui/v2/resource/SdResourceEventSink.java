package com.zwbd.agentnexus.sdui.v2.resource;

import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.transport.V2Contexts;
import org.springframework.stereotype.Component;

import java.util.List;

/** Routes negotiated SD events to the connection-scoped correlator. */
@Component
public class SdResourceEventSink implements V2Contexts.EventSink {
    private static final List<String> EVENT_NAMES = List.of(
            V2Names.AUDIO_PLAYBACK_STATE,
            V2Names.DISPLAY_LUA_RESULT, V2Names.DISPLAY_LUA_STATE,
            V2Names.STORAGE_STATUS_EVENT, V2Names.RESOURCE_INVENTORY_EVENT,
            V2Names.RESOURCE_TRANSFER_STATE_EVENT, V2Names.DISPLAY_RESOURCE_STATE_EVENT,
            V2Names.AUDIO_RESOURCE_STATE_EVENT, V2Names.STORAGE_FORMAT_RESULT_EVENT);
    private final SdEventAwaiter awaiter;

    public SdResourceEventSink(SdEventAwaiter awaiter) { this.awaiter = awaiter; }
    @Override public List<String> names() { return EVENT_NAMES; }
    @Override public void onEvent(V2Contexts.EventContext context) { awaiter.onEvent(context); }
}
