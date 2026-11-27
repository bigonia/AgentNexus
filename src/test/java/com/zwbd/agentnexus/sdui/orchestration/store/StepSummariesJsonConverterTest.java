package com.zwbd.agentnexus.sdui.orchestration.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.orchestration.entity.StepSummariesJsonConverter;
import com.zwbd.agentnexus.sdui.orchestration.run.StepSummary;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StepSummariesJsonConverterTest {

    @Test
    void roundTripsTypedSummariesInTheIndexedJsonDocumentShape() throws Exception {
        StepSummariesJsonConverter converter = new StepSummariesJsonConverter();
        Map<String, StepSummary> summaries = Map.of(
                "0", new StepSummary(0, "ai.stt", "device-1", "ok", Map.of("chars", 4), null),
                "1", new StepSummary(1, "audio.play", "device-1", "failed", Map.of(), "offline"));

        String json = converter.convertToDatabaseColumn(summaries);
        JsonNode document = new ObjectMapper().readTree(json);

        assertThat(document.get("0").get("action").asText()).isEqualTo("ai.stt");
        assertThat(document.get("0").has("error")).isFalse();
        assertThat(document.get("1").get("error").asText()).isEqualTo("offline");
        assertThat(converter.convertToEntityAttribute(json)).isEqualTo(summaries);
    }

    @Test
    void rejectsMalformedRunSummaryDocuments() {
        assertThatThrownBy(() -> new StepSummariesJsonConverter().convertToEntityAttribute("{"))
                .isInstanceOf(IllegalStateException.class);
    }
}
