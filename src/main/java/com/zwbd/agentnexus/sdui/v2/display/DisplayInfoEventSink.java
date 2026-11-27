package com.zwbd.agentnexus.sdui.v2.display;

import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.resource.SdEventAwaiter;
import com.zwbd.agentnexus.sdui.v2.transport.V2Contexts;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/** Reuses connection-scoped request correlation, including events arriving before ACK. */
@Component
@RequiredArgsConstructor
public class DisplayInfoEventSink implements V2Contexts.EventSink {
    private final SdEventAwaiter awaiter;

    @Override
    public List<String> names() { return List.of(V2Names.DISPLAY_INFO_EVENT); }

    @Override
    public void onEvent(V2Contexts.EventContext context) { awaiter.onEvent(context); }
}
