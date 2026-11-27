package com.zwbd.agentnexus.sdui.v2.display;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CustomPageValidatorTest {
    private final ObjectMapper json = new ObjectMapper();
    private final DevicePageCatalogService pages = mock(DevicePageCatalogService.class);
    private final CustomPageRuntimeService runtime = mock(CustomPageRuntimeService.class);
    private final CustomPageValidator validator = new CustomPageValidator(pages, runtime, json);

    private void declare(String type, Integer bytes) {
        var field = new DevicePageCatalogService.Field("value", type, "值", true,
                new BigDecimal("-1.5"), new BigDecimal("1.5"), null, bytes, null, List.of(), "", List.of());
        var page = new DevicePageCatalogService.Page("custom.test", "测试", "custom", "ready", "", "ready", true,
                "a".repeat(64), "", List.of(field), Map.of());
        when(pages.describe("device")).thenReturn(new DevicePageCatalogService.Catalog("device", "schema", true,
                "runtime", "", List.of(page)));
    }

    @Test void preservesDecimalBoundsAndRejectsFractionalIntegerValues() throws Exception {
        declare("number", null);
        assertDoesNotThrow(() -> validator.validate("device", "custom.test", json.readTree("{\"value\":-1.25}"), null));
        assertThrows(IllegalArgumentException.class, () -> validator.validate("device", "custom.test", json.readTree("{\"value\":1.51}"), null));
        declare("integer", null);
        assertThrows(IllegalArgumentException.class, () -> validator.validate("device", "custom.test", json.readTree("{\"value\":1.25}"), null));
    }

    @Test void countsUtf8BytesAndRejectsNullAndUnknownFields() throws Exception {
        declare("string", 5);
        assertDoesNotThrow(() -> validator.validate("device", "custom.test", json.readTree("{\"value\":\"中\"}"), null));
        for (String fields : List.of("{\"value\":\"中文\"}", "{\"value\":null}", "{\"value\":\"ok\",\"extra\":1}"))
            assertThrows(IllegalArgumentException.class, () -> validator.validate("device", "custom.test", json.readTree(fields), null));
    }

    @Test void acceptsFalseAndChecksWorkflowReferenceTypes() throws Exception {
        declare("boolean", null);
        assertDoesNotThrow(() -> validator.validate("device", "custom.test", json.readTree("{\"value\":false}"), null));
        var fields = json.readTree("{\"value\":{\"ref\":\"input.value\"}}");
        assertDoesNotThrow(() -> validator.validate("device", "custom.test", fields, Map.of("input.value", json.readTree("{\"type\":\"boolean\"}"))));
        assertThrows(IllegalArgumentException.class, () -> validator.validate("device", "custom.test", fields, Map.of("input.value", json.readTree("{\"type\":\"string\"}"))));
    }

    @Test void doesNotUsePreviouslyReadyStateWhenLatestQueryIsUnconfirmed() {
        declare("boolean", null);
        when(runtime.refresh("device")).thenReturn(CompletableFuture.completedFuture(null));
        when(runtime.state("device", "custom.test")).thenReturn("ready");
        assertThrows(java.util.concurrent.CompletionException.class,
                () -> validator.validateForSend("device", "custom.test", Map.of("value", false)).join());
    }
}
