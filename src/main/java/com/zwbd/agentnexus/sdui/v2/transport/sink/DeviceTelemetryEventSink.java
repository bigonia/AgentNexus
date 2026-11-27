package com.zwbd.agentnexus.sdui.v2.transport.sink;

import com.zwbd.agentnexus.sdui.device.persistence.DeviceTelemetryIngestionService;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.transport.V2Contexts;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.util.List;

/** One-way lcd085.v3 telemetry events; never sends a request result. */
@Component
@RequiredArgsConstructor
public class DeviceTelemetryEventSink implements V2Contexts.EventSink {
    private final DeviceConnectionRegistry connections;
    private final DeviceTelemetryIngestionService ingestion;

    @Override
    public List<String> names() {
        return List.of("device.telemetry");
    }

    @Override
    public void onEvent(V2Contexts.EventContext context) {
        if (!connections.isCurrent(context.deviceId(), context.generation())) return;
        connections.find(context.deviceId())
                .filter(connection -> connection.getGeneration() == context.generation())
                .ifPresent(connection -> ingestion.ingest(context.deviceId(), connection.sessionId(), context.body()));
    }
}
