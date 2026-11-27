package com.zwbd.agentnexus.sdui.orchestration.entity;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.orchestration.run.StepSummary;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.LinkedHashMap;
import java.util.Map;

/** JSON persistence adapter for indexed, typed execution step summaries. */
@Converter
public class StepSummariesJsonConverter implements AttributeConverter<Map<String, StepSummary>, String> {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, StepSummary>> TYPE = new TypeReference<>() { };

    @Override
    public String convertToDatabaseColumn(Map<String, StepSummary> value) {
        try {
            return MAPPER.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception e) {
            throw new IllegalArgumentException("invalid run step summaries", e);
        }
    }

    @Override
    public Map<String, StepSummary> convertToEntityAttribute(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return MAPPER.readValue(json, TYPE);
        } catch (Exception e) {
            throw new IllegalStateException("invalid run step summaries JSON", e);
        }
    }
}
