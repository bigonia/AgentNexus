package com.zwbd.agentnexus.sdui.device.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.time.LocalDateTime;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DeviceTelemetryIngestionServiceTest {
    private final SduiDeviceTelemetryRepository telemetry = mock(SduiDeviceTelemetryRepository.class);
    private final SduiDeviceRepository devices = mock(SduiDeviceRepository.class);
    private final DeviceTelemetryIngestionService service = new DeviceTelemetryIngestionService(telemetry, devices);

    private ObjectNode snapshot() {
        ObjectNode body = new ObjectMapper().createObjectNode();
        body.put("device_id", "002").put("wifi_rssi", -55).put("ip", "192.168.1.10")
                .put("temperature", 42.5);
        for (String field : new String[]{"uptime_s", "free_heap_internal", "largest_heap_internal",
                "free_heap_dma", "largest_heap_dma", "free_heap_psram", "largest_heap_psram",
                "free_heap_total", "frag_internal_pct", "frag_dma_pct", "frag_psram_pct"}) body.put(field, 50);
        for (String field : new String[]{"power_supported", "charging", "ext_power_present",
                "ext_power_ctrl", "ext_power_on"}) body.put(field, false);
        return body;
    }

    @Test
    void savesSnapshotWithAbsentBatteryAndUnavailableTemperature() {
        when(devices.touchCurrentSession(eq("002"), eq("session"), any(LocalDateTime.class))).thenReturn(1);
        ObjectNode body = snapshot().put("temperature", -1);
        service.ingest("002", "session", body);
        ArgumentCaptor<SduiDeviceTelemetry> saved = ArgumentCaptor.forClass(SduiDeviceTelemetry.class);
        verify(telemetry).save(saved.capture());
        assertEquals("002", saved.getValue().getDeviceId());
        assertEquals(-55, saved.getValue().getWifiRssi());
        assertEquals(50, saved.getValue().getFreeHeapPsram());
        assertNull(saved.getValue().getBatteryMv());
        assertNull(saved.getValue().getBatteryPct());
        assertNull(saved.getValue().getTemperature());
    }

    @Test
    void rejectsSpoofedDeviceWithoutUpdatingPresence() {
        assertThrows(ProtocolException.class, () -> service.ingest("001", "session", snapshot()));
        verifyNoInteractions(devices, telemetry);
    }

    @Test
    void rejectsInvalidMetricsBeforeWriting() {
        assertThrows(ProtocolException.class, () -> service.ingest("002", "session", snapshot().put("battery_pct", 101)));
        assertThrows(ProtocolException.class, () -> service.ingest("002", "session", snapshot().put("charging", "false")));
        verifyNoInteractions(devices, telemetry);
    }

    @Test
    void ignoresSnapshotFromReplacedSession() {
        service.ingest("002", "old-session", snapshot());
        verifyNoInteractions(telemetry);
    }
}
