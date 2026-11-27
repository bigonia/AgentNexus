package com.zwbd.agentnexus.sdui.v2.capability;

import com.zwbd.agentnexus.sdui.capability.contract.CapabilityManagementQuery;
import com.zwbd.agentnexus.sdui.capability.contract.DeviceActionCatalog;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;

class V2CapabilityManagementQueryTest {

    @Test
    void projectsProtocolTriggerIntoManagementContract() {
        CapabilityQueryService capabilities = mock(CapabilityQueryService.class);
        when(capabilities.triggers("device-1")).thenReturn(List.of(
                new CapabilitySchemaV2.TriggerSpec("button.ok", "button", true, 4)));
        V2CapabilityManagementQuery query = new V2CapabilityManagementQuery(
                capabilities, mock(DeviceActionCatalog.class));

        List<CapabilityManagementQuery.TriggerProjection> triggers = query.triggers("device-1");

        assertEquals(List.of(new CapabilityManagementQuery.TriggerProjection(
                "button.ok", "button", true, 4)), triggers);
        var json = new ObjectMapper().valueToTree(triggers.get(0));
        assertEquals("button.ok", json.get("id").asText());
        assertEquals("button", json.get("source").asText());
        assertEquals(true, json.get("configurable").asBoolean());
        assertEquals(4, json.get("maxResponses").asInt());
        assertFalse(json.has("trigger"));
    }

    @Test
    void projectsFullProtocolSchemaIntoApplicationOwnedDocument() {
        CapabilityQueryService capabilities = mock(CapabilityQueryService.class);
        CapabilitySchemaV2 schema = new CapabilitySchemaV2("lcd085.v2", "2", "lcd085",
                List.of(new CapabilitySchemaV2.TriggerSpec("button.ok", "button", true, 2)),
                List.of(new CapabilitySchemaV2.ActionSpec("feedback.rgb.set",
                        List.of(new CapabilitySchemaV2.ParamSpec("color", "enum", true,
                                null, null, List.of("red", "blue"))), List.of("binding"))),
                new CapabilitySchemaV2.Surface(
                        new CapabilitySchemaV2.ScreenSpec(128, 128, false),
                        new CapabilitySchemaV2.UiSpec(List.of("text"), List.of("section"),
                                java.util.Map.of("button.ok", "select")),
                        new CapabilitySchemaV2.ImageSpec(4096),
                        new CapabilitySchemaV2.CanvasSpec(List.of("128x128"), List.of(16), 30),
                        new CapabilitySchemaV2.AudioSpec(List.of("pcm_s16le"), 22050, 8192)));
        when(capabilities.schemaOf("device-1")).thenReturn(java.util.Optional.of(schema));
        V2CapabilityManagementQuery query = new V2CapabilityManagementQuery(
                capabilities, mock(DeviceActionCatalog.class));

        CapabilityManagementQuery.SchemaDocument document = query.schema("device-1").orElseThrow();
        var json = new ObjectMapper().valueToTree(document);

        assertEquals("lcd085.v2", document.protocolVersion());
        assertEquals("button.ok", document.triggers().get(0).id());
        assertEquals(List.of("red", "blue"), document.actions().get(0).params().get(0).values());
        assertEquals("select", json.at("/surface/ui/menuNativeInput/button.ok").asText());
        assertEquals(30, json.at("/surface/canvas/maxFps").asInt());
        assertEquals(new ObjectMapper().valueToTree(schema), json);
        assertFalse(json.has("schema"));
    }

    @Test
    void projectsActionsAndSyncStateAsTypedManagementValues() {
        CapabilityQueryService capabilities = mock(CapabilityQueryService.class);
        when(capabilities.actions("device-1")).thenReturn(List.of(new CapabilitySchemaV2.ActionSpec(
                "feedback.rgb.set", List.of(new CapabilitySchemaV2.ParamSpec(
                "brightness", "int", true, 0, 100, List.of())), List.of("binding"))));
        when(capabilities.sync("device-1")).thenReturn(new CapabilityQueryService.SyncStatus(
                "device-1", true, "READY", "lcd085.v2", "command-hash", "ui-hash",
                true, true, null, null, true));
        V2CapabilityManagementQuery query = new V2CapabilityManagementQuery(
                capabilities, mock(DeviceActionCatalog.class));

        CapabilityManagementQuery.ActionProjection action = query.actions("device-1").get(0);
        assertEquals("feedback.rgb.set", action.name());
        assertEquals(List.of("binding"), action.usableIn());
        assertEquals(true, action.usableInBinding());
        assertEquals(false, action.usableInRequest());
        assertEquals(new CapabilityManagementQuery.ActionParameterProjection(
                "brightness", "int", true, 0, 100, null, List.of()), action.params().get(0));
        var serializedAction = new ObjectMapper().valueToTree(action);
        assertEquals("feedback.rgb.set", serializedAction.get("name").asText());
        assertEquals("int", serializedAction.get("params").get(0).get("type").asText());
        assertFalse(serializedAction.get("params").get(0).has("values"));

        CapabilityManagementQuery.SyncProjection sync = query.sync("device-1");
        assertEquals("READY", sync.state());
        assertEquals("command-hash", sync.commandSchemaHash());
        assertEquals(true, sync.businessAllowed());

        var serializedSync = new ObjectMapper().valueToTree(sync);
        assertEquals("READY", serializedSync.get("state").asText());
        assertTrue(serializedSync.has("missingKind"));
        assertTrue(serializedSync.get("missingKind").isNull());
    }

    @Test
    void projectsSummaryOverviewAndBoardAggregatesAsTypedValues() {
        CapabilityQueryService capabilities = mock(CapabilityQueryService.class);
        CapabilityQueryService.BoardSummary board = new CapabilityQueryService.BoardSummary(
                "lcd085", "LCD_085", 2, 1, 1, List.of("device-1", "device-2"), 8, 4,
                "lcd085.v2", "2");
        CapabilitySchemaV2.Surface surface = new CapabilitySchemaV2.Surface(null,
                new CapabilitySchemaV2.UiSpec(List.of("text"), List.of("section")), null, null, null);
        when(capabilities.summary("device-1")).thenReturn(new CapabilityQueryService.CapabilitySummary(
                "device-1", true, "READY", "command-hash", "ui-hash", true,
                "lcd085", "lcd085.v2", "2", 8, 4, surface));
        when(capabilities.boards()).thenReturn(List.of(board));
        when(capabilities.board("lcd085")).thenReturn(java.util.Optional.of(board));
        when(capabilities.overview()).thenReturn(new CapabilityQueryService.CapabilityOverview(
                2, 1, 1, 2, List.of(board)));
        V2CapabilityManagementQuery query = new V2CapabilityManagementQuery(
                capabilities, mock(DeviceActionCatalog.class));

        CapabilityManagementQuery.SummaryProjection summary = query.summary("device-1");
        assertEquals("READY", summary.syncState());
        assertEquals("lcd085", summary.board());
        assertEquals(8, summary.actionCount());
        assertEquals("lcd085", query.board("lcd085").orElseThrow().board());
        assertEquals(2, query.overview().boards().get(0).deviceCount());

        var serializedSummary = new ObjectMapper().valueToTree(summary);
        assertEquals("command-hash", serializedSummary.get("commandSchemaHash").asText());
        assertTrue(serializedSummary.get("surface").get("ui").isObject());
        assertEquals(new ObjectMapper().valueToTree(surface), serializedSummary.get("surface"));
        var serializedBoard = new ObjectMapper().valueToTree(query.boards().get(0));
        assertEquals(1, serializedBoard.get("syncedCount").asInt());
        assertEquals("device-1", serializedBoard.get("exampleDeviceIds").get(0).asText());
    }

    @Test
    void projectsDocumentedActionsAndParameterConstraintsWithoutGenericMaps() {
        CapabilityQueryService capabilities = mock(CapabilityQueryService.class);
        DeviceActionCatalog catalog = mock(DeviceActionCatalog.class);
        DeviceActionCatalog.ParameterDocumentation schemaParam = new DeviceActionCatalog.ParameterDocumentation(
                "brightness", "int", true, 0, 100, null, null);
        DeviceActionCatalog.ParameterDocumentation documentedParam =
                new DeviceActionCatalog.ParameterDocumentation("brightness", "int", true,
                        0, 100, "percent", List.of());
        when(capabilities.schemaOf("device-1")).thenReturn(java.util.Optional.empty());
        when(catalog.deviceActions(isNull())).thenReturn(List.of(new DeviceActionCatalog.DeviceAction(
                "system.brightness.set", List.of("request"), false, true,
                List.of(schemaParam), "设置设备亮度", List.of(documentedParam))));
        V2CapabilityManagementQuery query = new V2CapabilityManagementQuery(capabilities, catalog);

        CapabilityManagementQuery.ActionProjection action = query.documentedActions("device-1").get(0);

        assertEquals("system.brightness.set", action.name());
        assertEquals("设置设备亮度", action.description());
        assertEquals(100, action.params().get(0).max());
        assertEquals("percent", action.parameters().get(0).unit());
        var json = new ObjectMapper().valueToTree(action);
        assertEquals("percent", json.get("parameters").get(0).get("unit").asText());
        assertFalse(json.get("parameters").get(0).has("values"));
    }
}
