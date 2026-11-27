package com.zwbd.agentnexus.sdui.v2.capability;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TerminalSchemaProjectionTest {

    private static final String UI_HASH =
            "772a6af3d078aec4679ed925f5de369ad9e955aaa86c32b6b99531c5530af331";

    private static final String COMMAND_JSON = """
            {"protocol_version":"lcd085.v3","schema_version":3,
             "commands":[
               {"name":"business.reset","invocable_from":["request"]},
               {"name":"business.scenes.replace","invocable_from":["request"]},
               {"name":"business.trigger","invocable_from":["request"]},
               {"name":"display.section.set","invocable_from":["request"]},
               {"name":"display.image.begin","invocable_from":["request"]},
               {"name":"display.image.end","invocable_from":["request"]},
               {"name":"display.canvas.open","invocable_from":["request"]},
               {"name":"display.canvas.close","invocable_from":["request"]},
               {"name":"system.volume.set","invocable_from":["request"]},
               {"name":"system.brightness.set","invocable_from":["request"]},
               {"name":"system.provisioning.start","invocable_from":["request"]},
               {"name":"system.reboot","invocable_from":["request"]},
               {"name":"audio.playback.start","invocable_from":["request"]},
               {"name":"audio.playback.stop","invocable_from":["request"]},
               {"name":"device.schema.get","invocable_from":["request"]},
               {"name":"device.schemas.ready","invocable_from":["request"]},
               {"name":"audio.capture.start","invocable_from":["request","binding"]},
               {"name":"audio.capture.stop","invocable_from":["request","binding"]},
               {"name":"audio.capture.toggle","invocable_from":["request","binding"]},
               {"name":"feedback.rgb.set","invocable_from":["request","binding"]},
               {"name":"feedback.rgb.off","invocable_from":["request","binding"]}],
             "triggers":["button.{pwr|plus}.{down|up|short_press|long_press}","platform.trigger.*"],
             "binding":{"steps":"step[1..4]"},
             "events":["device.hello","device.schema.begin","device.schema.end","device.ready",
                       "business.interaction","audio.capture.started","audio.capture.stopped"]}
            """.replaceAll("\\s+", "");

    private static final String UI_JSON = """
            {"ui_schema_version":1,
             "primary_view":{"single":true,"modes":["template","image","canvas"]},
             "templates":[{"type":"text_section","fields":["title?:string(0..64)","text:string(1..240)"]},
                           {"type":"status_section","fields":["title?:string(0..64)","value:string(1..64)","description?:string(0..128)"]},
                           {"type":"metrics_section","items":"2..4","fields":["label:string(1..32)","value:string(1..32)","unit?:string(0..16)"]},
                           {"type":"chart_section","points":"int16[2..32]"},
                           {"type":"menu_section","items":"1..5","fields":["label:string(1..48)","token:string(1..95)"],
                            "native_input":{"button.plus.short_press":"focus_next","button.pwr.short_press":"activate_selected"}}],
             "indexed_surface":{"sizes":[16,32,64,128],"square":true,"bits_per_index":[1,2,4],
                                "palette_entries":[2,4,16],"max_frame_bytes":8192,"image_binary":"0x21",
                                "canvas_binary":"0x22","full_frame_only":true,"scaled_to":"128x128"}}
            """.replaceAll("\\s+", "");

    @Test
    void projectsV3CommandAndUiSchema() throws Exception {
        assertEquals(UI_HASH, CapabilityHash.sha256Hex(UI_JSON.getBytes(StandardCharsets.UTF_8)));

        ObjectMapper mapper = new ObjectMapper();
        CapabilitySchemaV2 schema = TerminalSchemaProjection.project(
                mapper.readTree(COMMAND_JSON), mapper.readTree(UI_JSON), null);

        assertEquals(9, schema.triggers().size());
        assertEquals("physical", schema.trigger("button.plus.long_press").source());
        assertEquals("platform", schema.trigger("platform.trigger").source());
        assertEquals(21, schema.actions().stream().filter(CapabilitySchemaV2.ActionSpec::usableInRequest).count());
        assertEquals(5, schema.actions().stream().filter(CapabilitySchemaV2.ActionSpec::usableInBinding).count());
        assertTrue(schema.action("business.reset").usableInRequest());
        assertTrue(schema.action("audio.capture.start").usableInRequest());
        assertTrue(schema.events().contains("business.interaction"));
        assertEquals(List.of("text_section", "status_section", "metrics_section", "chart_section", "menu_section"),
                schema.surface().ui().sectionTypes());
        assertEquals(Map.of("button.plus.short_press", "focus_next",
                        "button.pwr.short_press", "activate_selected"),
                schema.surface().ui().menuNativeInput());
        assertEquals(java.util.List.of(1, 2, 4), schema.surface().canvas().colorBits());
        assertEquals(List.of(1, 2, 4), schema.surface().canvas().colorBits());
        assertTrue(schema.action("display.section.set").usableInRequest());
    }

    @Test
    void rejectsBindingOnlyCommand() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        String invalid = COMMAND_JSON.replace(
                "\"audio.capture.start\",\"invocable_from\":[\"request\",\"binding\"]",
                "\"audio.capture.start\",\"invocable_from\":[\"binding\"]");
        assertThrows(IllegalArgumentException.class, () -> TerminalSchemaProjection.project(
                mapper.readTree(invalid), mapper.readTree(UI_JSON), null));
    }

}
