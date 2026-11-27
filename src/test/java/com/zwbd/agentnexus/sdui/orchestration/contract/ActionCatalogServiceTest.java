package com.zwbd.agentnexus.sdui.orchestration.contract;

import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilities;
import com.zwbd.agentnexus.sdui.capability.contract.DeviceActionCatalog;
import com.zwbd.agentnexus.sdui.orchestration.catalog.ActionCatalogService;
import com.zwbd.agentnexus.sdui.orchestration.catalog.CapabilityPackaging;
import com.zwbd.agentnexus.sdui.orchestration.validate.PlatformActionContracts;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActionCatalogServiceTest {

    private final ActionCatalogService catalog = new ActionCatalogService(new PlatformActionContracts());

    @Test
    void returnsTypedDeviceActionAndSchemaParameterDocumentation() {
        DeviceCapabilities schema = new DeviceCapabilities(List.of(new DeviceCapabilities.Action(
                "system.brightness.set", List.of(new DeviceCapabilities.Parameter(
                "value", "int", true, 0, 100, null)), List.of("request"))), null);

        DeviceActionCatalog.DeviceAction action = catalog.deviceActions(schema).get(0);

        assertEquals("system.brightness.set", action.name());
        assertEquals(true, action.usableInRequest());
        assertEquals("value", action.params().get(0).name());
        assertEquals(100, action.params().get(0).max());
        assertEquals("device_schema", catalog.documentation(schema,
                catalog.entryOf(schema, action.name()).orElseThrow()).parametersSource());
    }

    @Test
    void returnsTypedTerminalContractParametersWhenSchemaHasNoParameterDetails() {
        DeviceCapabilities schema = new DeviceCapabilities(List.of(new DeviceCapabilities.Action(
                "display.image.begin", List.of(), List.of("request"))), null);

        DeviceActionCatalog.ActionDocumentation documentation = catalog.documentation(schema,
                catalog.entryOf(schema, "display.image.begin").orElseThrow());

        assertEquals("terminal_contract", documentation.parametersSource());
        assertEquals("format", documentation.parameters().get(0).name());
        assertEquals(List.of("png", "jpeg"), documentation.parameters().get(0).values());
        assertEquals("size", documentation.parameters().get(1).name());
        assertEquals("transfer_id", documentation.parameters().get(4).name());
        assertEquals("string", documentation.parameters().get(4).type());
    }

    @Test
    void exposesExecutableRecipesAndHidesTheirProtocolCommands() {
        DeviceCapabilities schema = new DeviceCapabilities(List.of(
                new DeviceCapabilities.Action("audio.capture.start", List.of(), List.of("request", "binding")),
                new DeviceCapabilities.Action("audio.capture.stop", List.of(), List.of("request", "binding")),
                new DeviceCapabilities.Action("audio.playback.start", List.of(), List.of("request")),
                new DeviceCapabilities.Action("audio.playback.stop", List.of(), List.of("request")),
                new DeviceCapabilities.Action("display.section.set", List.of(), List.of("request"))), null);

        assertTrue(CapabilityPackaging.supports(schema, "audio.play"));
        assertTrue(CapabilityPackaging.supports(schema, "audio.record"));
        assertEquals(com.zwbd.agentnexus.sdui.orchestration.model.ValueType.PRODUCT,
                catalog.entryOf(schema, "audio.record").orElseThrow().contract().out().get("result"));
        assertTrue(CapabilityPackaging.supports(schema, "ui.show"));
        assertTrue(catalog.entryOf(schema, "audio.play").isPresent());
        assertTrue(catalog.entryOf(schema, "ui.show").isPresent());
        assertFalse(CapabilityPackaging.directCommandVisible("audio.playback.start", true));
        assertFalse(CapabilityPackaging.directCommandVisible("display.section.set", false));
        assertFalse(CapabilityPackaging.directCommandVisible("business.reset", false));
        assertTrue(CapabilityPackaging.directCommandVisible("system.reboot", false));
        assertFalse(CapabilityPackaging.directCommandVisible("system.reboot", true));
    }

    @Test
    void imageAndCanvasRecipesRequireCommandsAndUiModes() {
        List<DeviceCapabilities.Action> commands = List.of(
                new DeviceCapabilities.Action("display.image.begin", List.of(), List.of("request")),
                new DeviceCapabilities.Action("display.image.end", List.of(), List.of("request")),
                new DeviceCapabilities.Action("display.info.get", List.of(), List.of("request")),
                new DeviceCapabilities.Action("display.image.status", List.of(), List.of("request")),
                new DeviceCapabilities.Action("display.canvas.open", List.of(), List.of("request")),
                new DeviceCapabilities.Action("display.canvas.close", List.of(), List.of("request")));
        DeviceCapabilities imageOnly = new DeviceCapabilities(commands,
                new DeviceCapabilities.Surface(null, List.of("image")));
        DeviceCapabilities both = new DeviceCapabilities(commands,
                new DeviceCapabilities.Surface(null, List.of("image", "canvas")));

        assertTrue(CapabilityPackaging.supports(imageOnly, "image.show"));
        assertFalse(CapabilityPackaging.supports(imageOnly, "canvas.play"));
        assertTrue(CapabilityPackaging.supports(both, "canvas.play"));
        assertEquals(com.zwbd.agentnexus.sdui.orchestration.model.ValueType.IMAGE,
                catalog.entryOf(both, "image.show").orElseThrow().contract().in().get("image"));
    }
    @Test
    void exposesFullBusinessCatalogBeforeDeviceSelectionAndTypedAudioResources() {
        var names = catalog.catalogFor(null).stream().map(ContractEntry::action).toList();
        assertTrue(names.containsAll(CapabilityPackaging.BUSINESS_ACTIONS));
        var record = catalog.entryOf(null, "audio.record").orElseThrow();
        assertEquals(com.zwbd.agentnexus.sdui.orchestration.model.ValueType.PRODUCT, record.contract().out().get("result"));
        assertEquals(com.zwbd.agentnexus.sdui.orchestration.model.ValueType.AUDIO,
                catalog.parameter("audio.play", "audio").orElseThrow());
        assertEquals(com.zwbd.agentnexus.sdui.orchestration.model.ValueType.TEXT,
                catalog.parameter("audio.play", "text").orElseThrow());
        assertEquals(com.zwbd.agentnexus.sdui.orchestration.model.ValueType.PRODUCT,
                catalog.output("audio.record", "result").orElseThrow());
    }
    @Test
    void exposesTypedCreationRecipesWithoutInventingBindingSupport() {
        var schema = new DeviceCapabilities(List.of(new DeviceCapabilities.Action("feedback.rgb.sequence.play", List.of(), List.of("request"))), null);
        assertTrue(CapabilityPackaging.supports(schema, "light.sequence"));
        var recipe = catalog.entryOf(schema, "light.sequence").orElseThrow();
        assertEquals(com.zwbd.agentnexus.sdui.orchestration.model.ValueType.TEXT, recipe.contract().in().get("creationId"));
        assertEquals(com.zwbd.agentnexus.sdui.orchestration.model.ValueType.NUMBER, catalog.parameter("light.sequence", "repeat").orElseThrow());
        assertEquals("creationId", catalog.documentation(schema, recipe).parameters().get(0).name());
    }

}
