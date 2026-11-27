package com.zwbd.agentnexus.sdui.v2.display;

import org.junit.jupiter.api.Test;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class ChartSectionValidatorTest {
    @Test
    void acceptsLegacyPointsAndThreeEqualSeries() {
        assertDoesNotThrow(() -> ChartSectionValidator.validate("chart_section", Map.of("points", List.of(-32768, 32767))));
        assertDoesNotThrow(() -> ChartSectionValidator.validate("chart_section", Map.of("chart_type", "area", "series",
                List.of(Map.of("points", List.of(1, 2)), Map.of("points", List.of(3, 4)), Map.of("points", List.of(5, 6))))));
    }

    @Test
    void rejectsBothSourcesUnequalSeriesAndCustomLabels() {
        assertThrows(IllegalArgumentException.class, () -> ChartSectionValidator.validate("chart_section",
                Map.of("points", List.of(1, 2), "series", List.of(Map.of("points", List.of(3, 4))))));
        assertThrows(IllegalArgumentException.class, () -> ChartSectionValidator.validate("chart_section",
                Map.of("series", List.of(Map.of("points", List.of(1, 2)), Map.of("points", List.of(1, 2, 3))))));
        assertThrows(IllegalArgumentException.class, () -> ChartSectionValidator.validate("chart_section",
                Map.of("series", List.of(Map.of("points", List.of(1, 2), "name", "custom")))));
    }

    @Test
    void appliesBarLimitAndInt16Bounds() {
        assertDoesNotThrow(() -> ChartSectionValidator.validate("chart_section", Map.of("chart_type", "bar", "points", Collections.nCopies(12, 1))));
        assertThrows(IllegalArgumentException.class, () -> ChartSectionValidator.validate("chart_section", Map.of("chart_type", "bar", "points", Collections.nCopies(13, 1))));
        assertDoesNotThrow(() -> ChartSectionValidator.validate("chart_section", Map.of("points", Collections.nCopies(32, 1))));
        assertThrows(IllegalArgumentException.class, () -> ChartSectionValidator.validate("chart_section", Map.of("points", List.of(0, 32768))));
        assertThrows(IllegalArgumentException.class, () -> ChartSectionValidator.validate("chart_section", Map.of("points", List.of(0, 1.5))));
    }

    @Test
    void validatesDistributionAndGaugeDefaults() {
        assertDoesNotThrow(() -> ChartSectionValidator.validate("distribution_section", Map.of("values", List.of(10, 20, 30, 40))));
        assertThrows(IllegalArgumentException.class, () -> ChartSectionValidator.validate("distribution_section", Map.of("values", List.of(1, 2, 3, 4, 5))));
        assertDoesNotThrow(() -> ChartSectionValidator.validate("gauge_section", Map.of("value", 75)));
        assertThrows(IllegalArgumentException.class, () -> ChartSectionValidator.validate("gauge_section", Map.of("value", 75, "min", 100, "max", 0)));
    }
}
