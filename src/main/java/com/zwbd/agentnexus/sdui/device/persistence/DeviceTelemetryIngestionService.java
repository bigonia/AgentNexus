package com.zwbd.agentnexus.sdui.device.persistence;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolException;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;

/** Persists a validated snapshot and presence timestamp in the same tenant transaction. */
@Service
@RequiredArgsConstructor
public class DeviceTelemetryIngestionService {
    private final SduiDeviceTelemetryRepository telemetry;
    private final SduiDeviceRepository devices;

    @Transactional
    public void ingest(String deviceId, String sessionId, JsonNode body) {
        if (body == null || !body.isObject() || !body.path("device_id").isTextual()
                || !deviceId.equals(body.path("device_id").textValue())) {
            throw new ProtocolException(ProtocolErrors.INVALID_VALUE, "telemetry device_id mismatch");
        }
        SduiDeviceTelemetry sample = new SduiDeviceTelemetry();
        sample.setDeviceId(deviceId);
        sample.setWifiRssi(integer(body, "wifi_rssi", false));
        sample.setUptimeS(integer(body, "uptime_s", false));
        sample.setFreeHeapInternal(integer(body, "free_heap_internal", false));
        sample.setLargestHeapInternal(integer(body, "largest_heap_internal", false));
        sample.setFreeHeapDma(integer(body, "free_heap_dma", false));
        sample.setLargestHeapDma(integer(body, "largest_heap_dma", false));
        sample.setFreeHeapPsram(integer(body, "free_heap_psram", false));
        sample.setLargestHeapPsram(integer(body, "largest_heap_psram", false));
        sample.setFreeHeapTotal(integer(body, "free_heap_total", false));
        sample.setFragInternalPct(integer(body, "frag_internal_pct", false));
        sample.setFragDmaPct(integer(body, "frag_dma_pct", false));
        sample.setFragPsramPct(integer(body, "frag_psram_pct", false));
        sample.setBatteryMv(integer(body, "battery_mv", true));
        sample.setBatteryPct(integer(body, "battery_pct", true));
        sample.setPowerSupported(bool(body, "power_supported"));
        sample.setCharging(bool(body, "charging"));
        sample.setExtPowerPresent(bool(body, "ext_power_present"));
        sample.setExtPowerCtrl(bool(body, "ext_power_ctrl"));
        sample.setExtPowerOn(bool(body, "ext_power_on"));
        JsonNode ip = body.get("ip");
        JsonNode temperature = body.get("temperature");
        if (ip == null || !ip.isTextual() || temperature == null || !temperature.isNumber()
                || !Double.isFinite(temperature.doubleValue())) {
            throw new ProtocolException(ProtocolErrors.INVALID_VALUE, "invalid telemetry ip or temperature");
        }
        sample.setIp(ip.textValue());
        sample.setTemperature(temperature.doubleValue() == -1 ? null : temperature.doubleValue());
        LocalDateTime now = LocalDateTime.now();
        if (devices.touchCurrentSession(deviceId, sessionId, now) != 1) {
            return;
        }
        sample.setCreatedAt(now);
        telemetry.save(sample);
    }

    private static Integer integer(JsonNode body, String field, boolean optional) {
        JsonNode value = body.get(field);
        if (value == null && optional) return null;
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new ProtocolException(ProtocolErrors.INVALID_VALUE, "invalid telemetry " + field);
        }
        int number = value.intValue();
        if ((!field.equals("wifi_rssi") && number < 0)
                || ((field.endsWith("_pct")) && number > 100)) {
            throw new ProtocolException(ProtocolErrors.INVALID_VALUE, "out of range telemetry " + field);
        }
        return number;
    }

    private static boolean bool(JsonNode body, String field) {
        JsonNode value = body.get(field);
        if (value == null || !value.isBoolean()) {
            throw new ProtocolException(ProtocolErrors.INVALID_VALUE, "invalid telemetry " + field);
        }
        return value.booleanValue();
    }
}
