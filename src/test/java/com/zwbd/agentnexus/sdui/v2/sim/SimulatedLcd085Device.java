package com.zwbd.agentnexus.sdui.v2.sim;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityHash;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import com.zwbd.agentnexus.sdui.v2.protocol.BinaryDataType;
import com.zwbd.agentnexus.sdui.v2.protocol.BinaryFrameCodecV2;
import com.zwbd.agentnexus.sdui.v2.protocol.Envelope;
import com.zwbd.agentnexus.sdui.v2.protocol.EnvelopeCodec;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * LCD_085 模拟终端（测试桩）。
 *
 * <p>为什么需要它：终端重构与平台侧升级并行，平台侧不能等真实固件才能验证协议。这个测试桩按
 * {@code docs/sdui/TERMINAL_CONTRACT.md} 定义的信封、二进制帧头与能力 Schema 形态
 * 构造上行报文、解析下行报文，使平台侧在无设备条件下也能做端到端回归。</p>
 *
 * <p>它只实现协议形态，不模拟终端的业务行为（不执行响应序列、不做音频编解码）。</p>
 */
public final class SimulatedLcd085Device {

    /**
     * 一个典型 LCD_085 固件的能力 Schema。
     *
     * <p><b>取值必须逐字来自终端接入指南</b>（§5.1 的 triggers / responses、§8 的 requests、
     * §6.1 的五类 Section、§9 的索引面限制）。这份常量是平台侧测试对"终端声明了什么"的唯一替身，
     * 一旦它用的是平台自己的命名（例如 {@code rgb.effect.set}、{@code prompt.play}），
     * 测试会全绿而真机必挂——因为校验器的动作门禁查的就是这份清单。</p>
     *
     * <p>两侧动作都要声明：{@code binding} 侧是终端能在本地响应序列里就地执行的动作，
     * {@code request} 侧是平台可以主动下发的动作。二者命名空间不同，且方向不可互换——
     * 只声明一侧就必须在另一侧不可达。</p>
     */
    public static final CapabilitySchemaV2 SCHEMA = new CapabilitySchemaV2(
            "lcd085.v3",
            "3",
            "LCD_085",
            List.of(
                    new CapabilitySchemaV2.TriggerSpec("button.pwr.down", "physical", true, 4),
                    new CapabilitySchemaV2.TriggerSpec("button.pwr.up", "physical", true, 4),
                    new CapabilitySchemaV2.TriggerSpec("button.pwr.short_press", "physical", true, 4),
                    new CapabilitySchemaV2.TriggerSpec("button.pwr.long_press", "physical", true, 4),
                    new CapabilitySchemaV2.TriggerSpec("button.plus.down", "physical", true, 4),
                    new CapabilitySchemaV2.TriggerSpec("button.plus.up", "physical", true, 4),
                    new CapabilitySchemaV2.TriggerSpec("button.plus.short_press", "physical", true, 4),
                    new CapabilitySchemaV2.TriggerSpec("button.plus.long_press", "physical", true, 4),
                    new CapabilitySchemaV2.TriggerSpec("platform.trigger", "platform", true, 4)
            ),
            List.of(
                    // ── 本地绑定额（指南 §5.1 responses）──
                    new CapabilitySchemaV2.ActionSpec("audio.capture.start", List.of(), List.of("request", "binding")),
                    new CapabilitySchemaV2.ActionSpec("audio.capture.stop", List.of(), List.of("request", "binding")),
                    new CapabilitySchemaV2.ActionSpec("audio.capture.toggle", List.of(), List.of("request", "binding")),
                    new CapabilitySchemaV2.ActionSpec("feedback.rgb.set", List.of(
                            new CapabilitySchemaV2.ParamSpec("r", "int", true, 0, 255, null),
                            new CapabilitySchemaV2.ParamSpec("g", "int", true, 0, 255, null),
                            new CapabilitySchemaV2.ParamSpec("b", "int", true, 0, 255, null),
                            new CapabilitySchemaV2.ParamSpec("brightness", "int", false, 0, 100, null)
                    ), List.of("request", "binding")),
                    new CapabilitySchemaV2.ActionSpec("feedback.rgb.off", List.of(), List.of("request", "binding")),
                    // ── 平台请求侧（指南 §8 + §5.1 + §6 + §7 + §3）──
                    // 只列终端真的声明过的请求名。旧协议的两个名字（capability.get、
                    // display.section）**不在**这里：终端从未声明它们，放进桩里会让
                    // "平台发了一个终端不认识的请求"这类缺陷在测试里显示为通过。
                    new CapabilitySchemaV2.ActionSpec("display.section.set", List.of(
                            new CapabilitySchemaV2.ParamSpec("scene", "object", false, null, null, null)
                    ), List.of("request")),
                    new CapabilitySchemaV2.ActionSpec("display.image.begin", List.of(), List.of("request")),
                    new CapabilitySchemaV2.ActionSpec("display.image.end", List.of(), List.of("request")),
                    new CapabilitySchemaV2.ActionSpec("display.canvas.open", List.of(), List.of("request")),
                    new CapabilitySchemaV2.ActionSpec("display.canvas.close", List.of(), List.of("request")),
                    new CapabilitySchemaV2.ActionSpec("audio.playback.start", List.of(), List.of("request")),
                    new CapabilitySchemaV2.ActionSpec("audio.playback.stop", List.of(), List.of("request")),
                    new CapabilitySchemaV2.ActionSpec("system.volume.set", List.of(
                            new CapabilitySchemaV2.ParamSpec("value", "int", true, 0, 100, null)
                    ), List.of("request")),
                    new CapabilitySchemaV2.ActionSpec("system.brightness.set", List.of(
                            new CapabilitySchemaV2.ParamSpec("value", "int", true, 0, 100, null)
                    ), List.of("request")),
                    new CapabilitySchemaV2.ActionSpec("system.reboot", List.of(), List.of("request")),
                    new CapabilitySchemaV2.ActionSpec("system.provisioning.start", List.of(), List.of("request")),
                    new CapabilitySchemaV2.ActionSpec("device.schema.get", List.of(
                            new CapabilitySchemaV2.ParamSpec("kind", "string", true, null, null, null)
                    ), List.of("request")),
                    new CapabilitySchemaV2.ActionSpec("device.schemas.ready", List.of(
                            new CapabilitySchemaV2.ParamSpec("command_hash", "string", true, null, null, null),
                            new CapabilitySchemaV2.ParamSpec("ui_hash", "string", true, null, null, null)
                    ), List.of("request")),
                    new CapabilitySchemaV2.ActionSpec("business.scenes.replace", List.of(
                            new CapabilitySchemaV2.ParamSpec("scenes", "array", true, null, null, null)
                    ), List.of("request")),
                    new CapabilitySchemaV2.ActionSpec("business.reset", List.of(), List.of("request")),
                    new CapabilitySchemaV2.ActionSpec("business.trigger", List.of(
                            new CapabilitySchemaV2.ParamSpec("token", "string", true, null, null, null)
                    ), List.of("request"))
            ),
            new CapabilitySchemaV2.Surface(
                    new CapabilitySchemaV2.ScreenSpec(128, 128, false),
                    new CapabilitySchemaV2.UiSpec(
                            List.of("status_section", "metrics_section", "text_section", "menu_section", "chart_section"),
                            List.of("template", "image", "canvas"),
                            Map.of("button.plus.short_press", "focus_next",
                                    "button.pwr.short_press", "activate_selected")),
                    new CapabilitySchemaV2.ImageSpec(8192),
                    new CapabilitySchemaV2.CanvasSpec(List.of("16x16", "32x32", "64x64", "128x128"),
                            List.of(1, 2, 4), 10),
                    new CapabilitySchemaV2.AudioSpec(List.of("pcm_s16le"), 22050, 65536)
            ));

    /**
     * 终端 Command Schema 的原始 JSON 形态（接入指南 §3.1）。
     *
     * <p>为什么与 {@link #SCHEMA} 并存：{@code SCHEMA} 是平台内部的能力投影（带参数约束，供校验器与
     * 动作映射使用），而协商路径吃的是**终端发来的原始字节**——两者字段完全不同。只留投影的话，
     * 协商测试会用一个终端永远不会发的东西当输入，测出来的绿没有意义。</p>
     */
    public static final String COMMAND_SCHEMA_JSON = """
            {"protocol_version":"lcd085.v3","schema_version":3,
             "commands":[
               {"name":"business.scenes.replace","invocable_from":["request"]},
               {"name":"business.reset","invocable_from":["request"]},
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
            """;

    /** 终端 UI Schema 的原始 JSON 形态（接入指南 §3.1）。 */
    public static final String UI_SCHEMA_JSON = """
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
            """;

    private final String deviceId;
    private final EnvelopeCodec codec;
    private final ObjectMapper objectMapper;
    private final List<Envelope> receivedFromPlatform = new ArrayList<>();

    public SimulatedLcd085Device(String deviceId, ObjectMapper objectMapper) {
        this.deviceId = deviceId;
        this.objectMapper = objectMapper;
        this.codec = new EnvelopeCodec(objectMapper);
    }

    public String deviceId() {
        return deviceId;
    }

    /** 终端在 {@code device.hello} 中声明的 command schema hash。 */
    public static final String COMMAND_SCHEMA_HASH = CapabilityHash.sha256Hex(COMMAND_SCHEMA_JSON);

    /** 终端在 {@code device.hello} 中声明的 ui schema hash。 */
    public static final String UI_SCHEMA_HASH = CapabilityHash.sha256Hex(UI_SCHEMA_JSON);

    /**
     * 连接查询参数。
     *
     * <p>v2 只在 query 里带 {@code deviceId}：协议版本与两份 hash 由连接建立后的
     * {@code device.hello} 事件携带，不再走 query（接入指南 §1）。</p>
     */
    public String connectionQuery() {
        return "?deviceId=" + deviceId;
    }

    // ── 上行：终端 → 平台 ────────────────────────────────────────────────────

    /**
     * 构造 {@code device.hello} 事件。
     *
     * <p>v2 里 hello 是**事件**（无 id），字段为 {@code protocol_version} / {@code command_schema_hash} /
     * {@code ui_schema_hash}；设备标识不重复携带，它来自连接 query（接入指南 §1、§3.1）。</p>
     */
    public String hello() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("protocol_version", "lcd085.v3");
        body.put("command_schema_hash", COMMAND_SCHEMA_HASH);
        body.put("ui_schema_hash", UI_SCHEMA_HASH);
        return codec.toJson(codec.encodeEvent(V2Names.DEVICE_HELLO, body));
    }

    /** 构造对平台请求的结果回执。 */
    public String result(String requestId, boolean ok, String error) {
        return codec.toJson(codec.encodeResult(requestId, ok, error));
    }

    /** 构造业务交互上报事件。 */
    public String interactionReport(String reportToken) {
        return codec.toJson(codec.encodeEvent(V2Names.PLATFORM_INTERACTION, Map.of("token", reportToken)));
    }

    /** 构造音频生命周期事件。 */
    public String audioEvent(String name, String reason) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (reason != null) {
            body.put("reason", reason);
        }
        return codec.toJson(codec.encodeEvent(name, body));
    }

    /** 构造能力 Schema 上传的二进制帧。 */
    public byte[] capabilitySchemaFrame() {
        try {
            byte[] payload = objectMapper.writeValueAsBytes(SCHEMA);
            return BinaryFrameCodecV2.encode(BinaryDataType.SCHEMA_CHUNK, payload, 65_536);
        } catch (Exception e) {
            throw new IllegalStateException("无法序列化模拟 Schema", e);
        }
    }

    /** 构造上行 PCM 帧。 */
    public byte[] audioFrame(int byteCount) {
        return BinaryFrameCodecV2.encode(BinaryDataType.AUDIO_UPLINK, new byte[byteCount], 65_536);
    }

    // ── 下行：平台 → 终端 ────────────────────────────────────────────────────

    /** 解析一条平台下发的 JSON 报文，并记录。 */
    public Envelope receive(String json) {
        Envelope envelope = codec.decode(json);
        receivedFromPlatform.add(envelope);
        return envelope;
    }

    public List<Envelope> receivedFromPlatform() {
        return List.copyOf(receivedFromPlatform);
    }

    public List<Envelope.Request> receivedRequests() {
        return receivedFromPlatform.stream()
                .filter(Envelope.Request.class::isInstance)
                .map(Envelope.Request.class::cast)
                .toList();
    }

    /** 最近一条收到的请求，按名查找。 */
    public Envelope.Request lastRequestNamed(String name) {
        List<Envelope.Request> matches = receivedRequests().stream()
                .filter(request -> request.name().equals(name))
                .toList();
        return matches.isEmpty() ? null : matches.get(matches.size() - 1);
    }

    public void reset() {
        receivedFromPlatform.clear();
    }
}
