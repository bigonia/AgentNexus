package com.zwbd.agentnexus.sdui.orchestration.entity;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceStatus;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.LinkedHashMap;
import java.util.Map;

/** JSON persistence adapter for per-device deployment outcome records. */
@Converter
public class DeviceStatusesJsonConverter implements AttributeConverter<Map<String, DeviceStatus>, String> {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private static final TypeReference<Map<String, DeviceStatus>> TYPE = new TypeReference<>() { };

    @Override
    public String convertToDatabaseColumn(Map<String, DeviceStatus> value) {
        try {
            Map<String, DeviceStatus> statuses = value == null ? Map.of() : value;
            validate(statuses);
            return MAPPER.writeValueAsString(statuses);
        } catch (Exception e) {
            throw new IllegalArgumentException("invalid deployment device statuses", e);
        }
    }

    @Override
    public Map<String, DeviceStatus> convertToEntityAttribute(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, DeviceStatus> statuses = MAPPER.readValue(json, TYPE);
            if (statuses == null) {
                throw new IllegalArgumentException("deployment device statuses must be a JSON object");
            }
            validate(statuses);
            return statuses;
        } catch (Exception e) {
            throw new IllegalStateException("invalid deployment device statuses JSON", e);
        }
    }

    private static void validate(Map<String, DeviceStatus> statuses) {
        statuses.forEach((deviceId, status) -> {
            if (deviceId == null || deviceId.isBlank()) {
                throw new IllegalArgumentException("deployment device status key must be a non-empty device id");
            }
            if (!deviceId.equals(deviceId.strip())) {
                throw new IllegalArgumentException("deployment device status key is not normalized: " + deviceId);
            }
            if (status == null) {
                throw new IllegalArgumentException("deployment device status must not be null: " + deviceId);
            }
        });
    }
}
