package com.zwbd.agentnexus.sdui.v2.local;

import com.zwbd.agentnexus.sdui.v2.resource.SdEventAwaiter;
import com.zwbd.agentnexus.sdui.v2.transport.V2Contexts;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class LocalProtocolEventSink implements V2Contexts.EventSink {
    private final SdEventAwaiter awaiter;
    private final LocalRecordingService recordings;
    @Override
    public List<String> names() {
        return List.of("audio.recording.state", "audio.recording.list", "audio.recording.segments",
                "audio.recording.removed", "resource.read.state");
    }
    @Override
    public void onEvent(V2Contexts.EventContext context) {
        awaiter.onEvent(context);
        if ("audio.recording.state".equals(context.name()))
            recordings.observe(context);
    }
}
