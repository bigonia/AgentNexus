package com.zwbd.agentnexus.sdui.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.v2.capability.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentLightSequenceServiceTest {
    private final CapabilityRegistryV2 registry = mock(CapabilityRegistryV2.class);
    private final CapabilityQueryService queries = mock(CapabilityQueryService.class);
    private final AgentLightSequenceService service = new AgentLightSequenceService(registry, queries, new com.zwbd.agentnexus.sdui.v2.protocol.EnvelopeCodec(new ObjectMapper()), new com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties());

    private Map<String, Object> sequence(int duration, int repeat) {
        return Map.of("repeat", repeat, "frames", List.of(Map.of("duration_ms", duration,
                "pixels", java.util.Collections.nCopies(8, "#ff0000"))));
    }

    @Test
    void validatesRepeatAndNamesMalformedFrameWithoutSendingAnything() {
        assertThatCode(() -> service.validate(sequence(200, 0))).doesNotThrowAnyException();
        assertThatCode(() -> service.validate(sequence(200, 3))).doesNotThrowAnyException();
        assertThatThrownBy(() -> service.validate(sequence(200, -1))).hasMessageContaining("repeat");
        assertThatThrownBy(() -> service.validate(Map.of("frames", List.of(Map.of("duration_ms", 200, "pixels", List.of("red"))))))
                .hasMessageContaining("frames[0].pixels[0]");
        verifyNoInteractions(registry, queries);
    }

    @Test
    void requiresExplicitDeviceSupportAndChecksAdvertisedLimits() throws Exception {
        var schema = new CapabilitySchemaV2("lcd085.v3", "10", "board", List.of(), List.of(
                new CapabilitySchemaV2.ActionSpec("feedback.rgb.sequence.play", List.of(), List.of("request"))), null);
        when(queries.schemaOf("device")).thenReturn(Optional.of(schema));
        assertThatThrownBy(() -> service.preflight("device", sequence(200, 3))).hasMessageContaining("RGB");
        var json = new ObjectMapper().readTree("""
                {"rgb":{"supported":true,"color_format":"rgb888","sequence_supported":true,"pixel_count":8,"max_frames":64,"min_duration_ms":20,"max_duration_ms":60000}}
                """);
        when(registry.rawSchemaFor("device", SchemaKind.COMMAND)).thenReturn(Optional.of(new TerminalSchema(SchemaKind.COMMAND, "hash", new byte[]{1}, json)));
        assertThatCode(() -> service.preflight("device", sequence(200, 3))).doesNotThrowAnyException();
        assertThatThrownBy(() -> service.preflight("device", sequence(19, 3))).hasMessageContaining("frames[0].duration_ms");
        assertThatThrownBy(() -> service.preflight("device", Map.of("frames", List.of(Map.of("duration_ms", 200, "pixels", List.of("#000000"))))))
                .hasMessageContaining("8");
    }
    private com.fasterxml.jackson.databind.node.ObjectNode declareRgb() throws Exception {
        var commands = List.of("feedback.rgb.frame.set", "feedback.rgb.sequence.play", "feedback.rgb.sequence.stop", "feedback.rgb.set", "feedback.rgb.off");
        when(queries.schemaOf("device")).thenReturn(Optional.of(new CapabilitySchemaV2("lcd085.v3", "10", "board", List.of(),
                commands.stream().map(name -> new CapabilitySchemaV2.ActionSpec(name, List.of(), List.of("request"))).toList(), null)));
        var json = (com.fasterxml.jackson.databind.node.ObjectNode) new ObjectMapper().readTree("""
                {"rgb":{"supported":true,"pixel_count":8,"color_format":"rgb888","frame_supported":true,"sequence_supported":true,"max_frames":64,"min_duration_ms":20,"max_duration_ms":60000}}
                """);
        when(registry.rawSchemaFor("device", SchemaKind.COMMAND)).thenReturn(Optional.of(new TerminalSchema(SchemaKind.COMMAND, "hash", new byte[]{1}, json)));
        return (com.fasterxml.jackson.databind.node.ObjectNode) json.get("rgb");
    }

    @Test
    void hardwareFlagWinsOverCommandAndFrameDeclarations() throws Exception {
        var rgb = declareRgb();
        rgb.put("supported", false).put("pixel_count", 0);
        assertThat(service.supports("device", "feedback.rgb.set")).isFalse();
        assertThat(service.supports("device", "feedback.rgb.sequence.play")).isFalse();
        assertThatThrownBy(() -> service.preflight("device", sequence(200, 0))).hasMessageContaining("RGB");
    }

    @Test
    void complete64FrameRequestFitsAndLimitsComeFromDevice() throws Exception {
        var rgb = declareRgb();
        var frame = ((List<?>) sequence(200, 0).get("frames")).get(0);
        assertThatCode(() -> service.preflight("device", Map.of("frames", java.util.Collections.nCopies(64, frame), "repeat", 0)))
                .doesNotThrowAnyException();
        rgb.put("max_frames", 1);
        assertThatThrownBy(() -> service.preflight("device", Map.of("frames", List.of(frame, frame))))
                .hasMessageContaining("上限 1");
        rgb.put("max_frames", 65).put("min_duration_ms", 10).put("max_duration_ms", 100000);
        assertThatCode(() -> service.preflight("device", Map.of("frames", java.util.Collections.nCopies(65, frame))))
                .doesNotThrowAnyException();
        assertThatCode(() -> service.preflight("device", sequence(70000, 1))).doesNotThrowAnyException();
    }

    @Test
    void acceptsIntegerValuedNumbersAndStopDefaultsButRejectsNullAndFractions() throws Exception {
        declareRgb();
        var pixels = java.util.Collections.nCopies(8, "#ff0000");
        assertThatCode(() -> service.preflightCommand("device", "feedback.rgb.sequence.play",
                Map.of("frames", List.of(Map.of("duration_ms", 20.0, "pixels", pixels)))))
                .doesNotThrowAnyException();
        assertThatCode(() -> service.preflightCommand("device", "feedback.rgb.sequence.stop", Map.of())).doesNotThrowAnyException();
        assertThatCode(() -> service.preflightCommand("device", "feedback.rgb.sequence.stop", Map.of("end_action", "off"))).doesNotThrowAnyException();
        var frame = new java.util.LinkedHashMap<String, Object>(Map.of("pixels", pixels));
        frame.put("brightness", null);
        assertThatThrownBy(() -> service.preflightFrame("device", frame)).hasMessageContaining("brightness");
        assertThatThrownBy(() -> service.preflight("device", Map.of("frames", List.of(Map.of("duration_ms", 20.5, "pixels", pixels)))))
                .hasMessageContaining("duration_ms");
        assertThatThrownBy(() -> service.validate(Map.of("repeat", "3", "frames", List.of(Map.of("duration_ms", 20, "pixels", pixels)))))
                .hasMessageContaining("repeat");
    }

}
