package com.zwbd.agentnexus.sdui.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.capability.SchemaKind;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/** Shared authoring and device preflight. No execution events or state queries. */
@Service
@RequiredArgsConstructor
public class AgentLightSequenceService {
    private final CapabilityRegistryV2 capabilities;
    private final com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService queries;
    private final com.zwbd.agentnexus.sdui.v2.protocol.EnvelopeCodec codec;
    private final com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties properties;

    public JsonNode declaration(String device) {
        return capabilities.rawSchemaFor(device, SchemaKind.COMMAND)
                .map(raw -> raw.json().path("rgb")).filter(JsonNode::isObject).<JsonNode>map(JsonNode::deepCopy).orElse(null);
    }

    public JsonNode knownDeclaration(String device) {
        return capabilities.knownRawSchemaFor(device, SchemaKind.COMMAND)
                .map(raw -> raw.json().path("rgb")).filter(JsonNode::isObject).<JsonNode>map(JsonNode::deepCopy).orElse(null);
    }

    public boolean supports(String device, String command) { return supports(device, command, false); }

    private boolean supports(String device, String command, boolean known) {
        var rgb = known ? knownDeclaration(device) : declaration(device);
        if (rgb == null || !rgb.path("supported").isBoolean() || !rgb.path("supported").booleanValue()
                || !rgb.path("pixel_count").canConvertToInt() || rgb.path("pixel_count").asInt() <= 0) return false;
        var schema = (known ? queries.knownSchemaOf(device) : queries.schemaOf(device)).orElse(null);
        var action = schema == null ? null : schema.action(command);
        if (action == null || !action.usableInRequest()) return false;
        return switch (command) {
            case "feedback.rgb.frame.set" -> rgb.path("frame_supported").asBoolean() && "rgb888".equals(rgb.path("color_format").asText());
            case "feedback.rgb.sequence.play", "feedback.rgb.sequence.stop" -> rgb.path("sequence_supported").asBoolean() && "rgb888".equals(rgb.path("color_format").asText());
            case "feedback.rgb.set", "feedback.rgb.off" -> true;
            default -> false;
        };
    }

    public void preflightCommand(String device, String command, Map<String, Object> body) {
        if (!supports(device, command)) throw new IllegalArgumentException("设备未声明可用的 RGB 能力或对应命令");
        switch (command) {
            case "feedback.rgb.frame.set" -> preflightFrame(device, body);
            case "feedback.rgb.sequence.play" -> preflight(device, body);
            case "feedback.rgb.sequence.stop" -> AgentInputValidator.validate(body, Map.of("type", "object", "properties",
                    Map.of("end_action", Map.of("type", "string", "enum", List.of("hold", "off"))), "additionalProperties", false), "body");
            case "feedback.rgb.off" -> { if (!body.isEmpty()) throw new IllegalArgumentException("关灯不接受参数"); }
            case "feedback.rgb.set" -> AgentInputValidator.validate(body, Map.of("type", "object", "properties", Map.of(
                    "r", integer(0,255), "g", integer(0,255), "b", integer(0,255), "brightness", integer(0,100),
                    "mode", Map.of("type", "string", "enum", List.of("solid", "blink", "breathe", "rainbow", "chase"))),
                    "required", List.of("r", "g", "b", "brightness"), "additionalProperties", false), "body");
            default -> throw new IllegalArgumentException("未知灯光命令");
        }
    }

    public static Map<String, Object> schema() {
        var color = Map.of("type", "string", "pattern", "^#[0-9a-fA-F]{6}$");
        var frame = Map.of("type", "object", "properties", Map.of(
                "duration_ms", integer(1, Integer.MAX_VALUE),
                "pixels", Map.of("type", "array", "minItems", 1, "items", color)),
                "required", List.of("duration_ms", "pixels"), "additionalProperties", false);
        return Map.of("type", "object", "properties", Map.of(
                "brightness", integer(0, 100), "repeat", integer(0, 65535),
                "end_action", Map.of("type", "string", "enum", List.of("hold", "off")),
                "frames", Map.of("type", "array", "minItems", 1, "items", frame)),
                "required", List.of("frames"), "additionalProperties", false);
    }

    public static Map<String, Object> frameSchema() {
        return Map.of("type", "object", "properties", Map.of("brightness", integer(0, 100),
                "pixels", Map.of("type", "array", "minItems", 1,
                        "items", Map.of("type", "string", "pattern", "^#[0-9a-fA-F]{6}$"))),
                "required", List.of("pixels"), "additionalProperties", false);
    }

    public void preflightFrame(String device, Map<String, Object> frame) {
        if (!supports(device, "feedback.rgb.frame.set")) throw new IllegalArgumentException("设备不支持单帧自定义灯光");
        AgentInputValidator.validate(frame, frameSchema(), "frame");
        var schema = queries.schemaOf(device).orElseThrow(() -> new IllegalArgumentException("设备能力未就绪"));
        var action = schema.action("feedback.rgb.frame.set");
        var rgb = capabilities.rawSchemaFor(device, SchemaKind.COMMAND).map(raw -> raw.json().path("rgb")).orElse(null);
        if (action == null || !action.usableInRequest() || rgb == null || !rgb.path("supported").asBoolean() || !rgb.path("frame_supported").asBoolean())
            throw new IllegalArgumentException("设备未声明单帧自定义灯光能力");
        requireRgb888(rgb);
        int count = positive(rgb, "pixel_count");
        if (((List<?>) frame.get("pixels")).size() != count) throw new IllegalArgumentException("frame.pixels 必须包含 " + count + " 项");
        checkSize("feedback.rgb.frame.set", frame);
    }

    public void validate(Map<String, Object> content) {
        AgentInputValidator.validate(content, schema(), "content");
        int pixels = -1;
        List<?> frames = (List<?>) content.get("frames");
        for (int i = 0; i < frames.size(); i++) {
            int count = ((List<?>) ((Map<?, ?>) frames.get(i)).get("pixels")).size();
            if (pixels != -1 && count != pixels) throw new IllegalArgumentException("content.frames[" + i + "].pixels 必须与其他帧等长");
            pixels = count;
        }
    }

    public Map<String, Object> options(String device) {
        var rgb = declaration(device);
        boolean frame = supports(device, "feedback.rgb.frame.set");
        boolean sequence = supports(device, "feedback.rgb.sequence.play");
        return Map.of("supported", rgb != null && rgb.path("supported").asBoolean(),
                "frameSupported", frame, "sequenceSupported", sequence,
                "stopSupported", supports(device, "feedback.rgb.sequence.stop"),
                "limits", rgb == null ? Map.of() : rgb,
                "operations", Map.of("frame", "set_light_frame", "sequence", "play_light_sequence", "stop", "stop_light_sequence", "reuse", "use_creation"),
                "confirmation", "command_processed_not_refresh_or_playback_end");
    }

    public void preflightKnown(String device, Map<String, Object> content) { preflight(device, content, true); }

    public void preflight(String device, Map<String, Object> content) { preflight(device, content, false); }

    private void preflight(String device, Map<String, Object> content, boolean known) {
        if (!supports(device, "feedback.rgb.sequence.play", known)) throw new IllegalArgumentException("设备不支持 RGB 自定义灯光序列");
        validate(content);
        var schema = (known ? queries.knownSchemaOf(device) : queries.schemaOf(device)).orElseThrow(() -> new IllegalArgumentException("设备能力未就绪"));
        var action = schema.action("feedback.rgb.sequence.play");
        if (action == null || !action.usableInRequest()) throw new IllegalArgumentException("设备未声明自定义灯光序列能力");
        JsonNode rgb = known ? knownDeclaration(device) : declaration(device);
        if (rgb == null || !rgb.path("supported").asBoolean() || !rgb.path("sequence_supported").asBoolean())
            throw new IllegalArgumentException("设备未声明完整 RGB 序列限制，不猜测灯珠数或时长");
        requireRgb888(rgb);
        int count = positive(rgb, "pixel_count"), maxFrames = positive(rgb, "max_frames");
        int min = positive(rgb, "min_duration_ms"), max = positive(rgb, "max_duration_ms");
        if (min > max) throw new IllegalArgumentException("设备 RGB 时长限制无效");
        List<?> frames = (List<?>) content.get("frames");
        if (frames.size() > maxFrames) throw new IllegalArgumentException("content.frames 超出设备上限 " + maxFrames);
        for (int i = 0; i < frames.size(); i++) {
            Map<?, ?> frame = (Map<?, ?>) frames.get(i);
            if (((List<?>) frame.get("pixels")).size() != count)
                throw new IllegalArgumentException("content.frames[" + i + "].pixels 必须包含 " + count + " 项");
            int duration = AgentCanvasRenderer.integer(frame.get("duration_ms"), "duration_ms");
            if (duration < min || duration > max)
                throw new IllegalArgumentException("content.frames[" + i + "].duration_ms 超出设备范围 " + min + "～" + max);
        }
        checkSize("feedback.rgb.sequence.play", content);
    }

    private void checkSize(String command, Map<String, Object> body) {
        // Reserve the entire protocol ID budget, not only the current UUID length.
        int bytes = codec.toJson(codec.encodeRequest("x".repeat(63), command, body))
                .getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        int limit = Math.min(9216, properties.getMaxMessageBytes());
        if (bytes > limit)
            throw new IllegalArgumentException("完整灯光请求大小 " + bytes + " 字节，超过消息上限 " + limit);
    }

    private static void requireRgb888(JsonNode rgb) {
        if (!"rgb888".equals(rgb.path("color_format").asText()))
            throw new IllegalArgumentException("设备未声明rgb888灯光颜色格式");
    }

    private static int positive(JsonNode rgb, String key) {
        JsonNode value = rgb.path(key);
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() <= 0)
            throw new IllegalArgumentException("设备 RGB 缺少有效限制 " + key);
        return value.asInt();
    }

    private static Map<String, Object> integer(int min, int max) { return Map.of("type", "integer", "minimum", min, "maximum", max); }
}
