package com.zwbd.agentnexus.sdui.orchestration.entity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceBindings;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/** JSON persistence adapter for the fixed deployment slot binding document. */
@Converter
public class DeviceBindingsJsonConverter implements AttributeConverter<DeviceBindings, String> {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Override
    public String convertToDatabaseColumn(DeviceBindings value) {
        try {
            return MAPPER.writeValueAsString(value == null ? new DeviceBindings(null, null) : value);
        } catch (Exception e) {
            throw new IllegalArgumentException("invalid deployment slot bindings", e);
        }
    }

    @Override
    public DeviceBindings convertToEntityAttribute(String json) {
        if (json == null || json.isBlank()) {
            return new DeviceBindings(null, null);
        }
        try {
            DeviceBindings bindings = MAPPER.readValue(json, DeviceBindings.class);
            if (bindings == null) {
                throw new IllegalArgumentException("deployment slot bindings must be a JSON object");
            }
            return bindings;
        } catch (Exception e) {
            throw new IllegalStateException("invalid deployment slot bindings JSON", e);
        }
    }
}
