package com.zwbd.agentnexus.sdui.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.zwbd.agentnexus.sdui.orchestration.catalog.CapabilityPackaging;
import com.zwbd.agentnexus.sdui.orchestration.ui.UiTemplateCatalog;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import com.zwbd.agentnexus.sdui.v2.capability.V2CapabilityProjection;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Agent 接入的能力档案（AGENT_ACCESS_DESIGN §4）。
 *
 * <h2>对外契约以"使用意图"为粒度</h2>
 * <p>档案里的操作不是终端原始命令，而是外部调用方一眼能懂的意图（播报文字、显示图片…），
 * 与调试台共用同一份封装判据（{@link CapabilityPackaging}）：包装过的能力只露包装名，
 * 简单命令（灯光）直接露动作名。一台设备的可用操作由它声明过的 Schema 决定——
 * 不按型号假定（§4.2），清单只是缓存提示，执行时仍按目标设备当前能力校验。</p>
 *
 * <h2>profileId = 内容 hash</h2>
 * <p>对最终输出的能力与 UI 契约做稳定序列化（键排序的 JSON）后取 SHA-256，
 * 多台拥有相同能力的设备共享同一份档案（§4.1 的清单去重）。在线状态、设备名称等
 * 动态或设备专属信息不参与计算。</p>
 *
 * <h2>离线可读</h2>
 * <p>档案从 {@link CapabilityQueryService#knownSchemaOf} 构建（协商态优先、回落留存快照），
 * 设备离线也能被 Agent 发现"它会什么"；只有执行才要求在线。</p>
 */
@Slf4j
@Service
public class AgentProfileService {

    /** 成功响应的确认点说明（§3.3：成功表示"本次请求可取得的终端响应确认"，不是整段播放结束）。 */
    static final String CONFIRM_AUDIO = "成功表示终端已确认接收全部音频帧（audio.playback.stop 已被确认），不代表扬声器播放结束";
    static final String CONFIRM_LIGHT = "成功表示终端已确认灯光设置";
    static final String CONFIRM_VIEW = "成功表示终端已确认显示";

    static final String ACTION_LIGHT_ON = "feedback.rgb.set";
    static final String ACTION_LIGHT_OFF = "feedback.rgb.off";

    /** 单次音频播放的 PCM 上限（与调试台音频下行一致：约 47 秒 22050Hz 单声道）。 */
    static final int MAX_PCM_BYTES = 2 * 1024 * 1024;

    private final CapabilityQueryService capabilities;
    private final UiTemplateCatalog templates;
    private final ObjectMapper canonical = new ObjectMapper()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);

    private AgentLightSequenceService rgb;

    @org.springframework.beans.factory.annotation.Autowired
    public void setRgb(AgentLightSequenceService service) { this.rgb = service; }

    public AgentProfileService(CapabilityQueryService capabilities, UiTemplateCatalog templates) {
        this.capabilities = capabilities;
        this.templates = templates;
    }

    /**
     * 一台设备的对外能力档案。能力 Schema 从未声明过（连留存快照都没有）时为空——
     * 这台设备对 Agent 暂时"什么都不会"，如实缺档而不是编造默认能力。
     */
    public Optional<Profile> profileOf(String deviceId) {
        CapabilitySchemaV2 schema = capabilities.knownSchemaOf(deviceId).orElse(null);
        if (schema == null) {
            return Optional.empty();
        }
        Map<String, Object> content = buildContent(schema);
        if (rgb != null) {
            var declaration = rgb.knownDeclaration(deviceId);
            if (declaration != null) content.put("rgb", declaration);
            if (declaration == null || !declaration.path("supported").asBoolean()) {
                @SuppressWarnings("unchecked")
                var operations = (List<Map<String, Object>>) content.get("operations");
                content.put("operations", operations.stream().filter(op -> !Set.of("light", "light_off").contains(op.get("name"))).toList());
            }
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> surface = (Map<String, Object>) content.get("surface");
        if (surface.get("ui") instanceof Map<?, ?> rawUi) {
            @SuppressWarnings("unchecked") Map<String, Object> ui = (Map<String, Object>) rawUi;
            ui.put("sections", templates.forDevice(deviceId));
        }
        return Optional.of(new Profile(profileIdOf(content), content));
    }

    /**
     * 按 profileId 反查档案。当前账号下任一可见设备命中即可——档案按内容去重，
     * 哪台设备提供的同一份内容都成立。设备量不大，逐台构建即可，不建索引。
     */
    public Optional<Profile> findByProfileId(String profileId) {
        if (profileId == null || profileId.isBlank()) {
            return Optional.empty();
        }
        for (var device : capabilities.visibleDevices()) {
            Optional<Profile> profile = profileOf(device.deviceId());
            if (profile.isPresent() && profileId.equals(profile.get().profileId())) {
                return profile;
            }
        }
        return Optional.empty();
    }

    /** 设备列表用的意图摘要标签（§4.1 示例：灯光 / 文字播报 / 页面 / Canvas）。 */
    public List<String> summaryOf(Map<String, Object> content) {
        List<String> labels = new ArrayList<>();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> operations = (List<Map<String, Object>>) content.get("operations");
        if (operations == null) {
            return labels;
        }
        Set<String> names = new java.util.HashSet<>();
        for (Map<String, Object> operation : operations) {
            names.add(String.valueOf(operation.get("name")));
        }
        if (names.contains("light")) labels.add("灯光");
        if (names.contains("speak")) labels.add("文字播报");
        if (names.contains("tone")) labels.add("提示音");
        if (names.contains("play_audio") || names.contains("play_material")) labels.add("音频播放");
        if (names.contains("show_page")) labels.add("页面");
        if (names.contains("show_image") || names.contains("show_material")) labels.add("图片");
        if (names.contains("draw_canvas")) labels.add("Canvas");
        if (names.contains("set_volume")) labels.add("音量");
        if (names.contains("set_brightness")) labels.add("屏幕亮度");
        if (names.contains("show_idle")) labels.add("等待页");
        return labels;
    }

    // ── 档案内容 ────────────────────────────────────────────────────────────

    private Map<String, Object> buildContent(CapabilitySchemaV2 schema) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("protocolVersion", schema.protocolVersion());
        content.put("schemaVersion", schema.schemaVersion());
        content.put("operations", operationsOf(schema));
        content.put("surface", surfaceOf(schema.surface()));
        content.put("execution", Map.of(
                "commands", "Studio 与 MCP 按设备命令顺序执行，无控制会话和接管。后续播放、灯光命令覆盖旧效果。",
                "display", "一次性页面默认展示10秒，durationSeconds 指定时长，到期恢复覆盖前页面；重连或重启后，有应用入口时直接进入统一应用列表，否则进入业务选择页。",
                "recording", "录音期间拒绝冲突操作，需正常结束录音；SD 修改按完整任务排队。"));
        return content;
    }

    private List<Map<String, Object>> operationsOf(CapabilitySchemaV2 schema) {
        var capabilities = V2CapabilityProjection.from(schema);
        List<Map<String, Object>> operations = new ArrayList<>();
        if (CapabilityPackaging.supports(capabilities, "ui.show")) {
            operations.add(operation("show_page", "显示非菜单页面",
                    Map.of(
                            "sectionType", Map.of("type", "string", "required", true,
                                    "values", sectionTypes(schema).stream().filter(type -> !"menu_section".equals(type)).toList()),
                            "fields", Map.of("type", "object", "required", true,
                                    "description", "该 Section 类型的字段集，按设备 UI Schema 填写")),
                    CONFIRM_VIEW));
        }
        boolean audio = CapabilityPackaging.supports(capabilities, "audio.play");
        if (audio) {
            operations.add(operation("speak", "播报文字：平台合成语音（TTS）后下发播放",
                    Map.of("text", Map.of("type", "string", "required", true, "maxLength", 500)),
                    CONFIRM_AUDIO));
            operations.add(operation("tone", "播放内置提示音",
                    Map.of("tone", Map.of("type", "string", "required", true,
                            "values", List.of("short", "double", "low"))),
                    CONFIRM_AUDIO));
            operations.add(operation("play_audio", "播放一次上传的音频：平台转码为 22050Hz 单声道 16bit PCM 后下发",
                    Map.of("audio", Map.of("type", "binary", "required", true,
                            "description", "WAV 或常见音频格式（MP3/OGG 等），平台转码后播放；转码后 PCM 不超过 "
                                    + MAX_PCM_BYTES + " 字节")),
                    CONFIRM_AUDIO));
        }
        if (schema.action(ACTION_LIGHT_ON) != null) {
            operations.add(operation("light", "控制 RGB 指示灯的颜色与亮度", lightParams(schema), CONFIRM_LIGHT));
        }
        if (schema.action(ACTION_LIGHT_OFF) != null) {
            operations.add(operation("light_off", "关闭 RGB 指示灯", Map.of(), CONFIRM_LIGHT));
        }
        if (CapabilityPackaging.supports(capabilities, "image.show")) {
            operations.add(operation("show_image", "展示已有图片资源；自由绘制使用 draw_canvas，平台缩放转换后下发",
                    Map.of("image", Map.of("type", "binary", "required", true,
                            "description", "PNG/JPEG（≤2MiB），平台查询屏幕并适配尺寸、合成背景，以完整颜色显示")),
                    CONFIRM_VIEW));
        }
        if (CapabilityPackaging.supports(capabilities, "canvas.play")) {
            for (String name : List.of("draw_canvas", "preview_canvas")) operations.add(operation(name,
                    name.equals("draw_canvas") ? "自由绘制并展示画布，默认单帧静态，多帧可选" : "预览量化后的最终画布，不向设备发送",
                    Map.of("resolution", Map.of("type","int","values",List.of(16,32,64,128),"default",128),
                            "colorBits",Map.of("type","int","values",List.of(1,2,4),"default",4),
                            "text",Map.of("type","string","maxLength",500),
                            "commands",Map.of("type","array","maxItems",256),
                            "frames",Map.of("type","array","maxItems",120),
                            "fps",Map.of("type","int","min",1,"max",30,"default",10)),
                    name.equals("draw_canvas") ? CONFIRM_VIEW : "仅生成预览，不保证真机物理显示效果"));
        }
        if (schema.action("system.volume.set") != null) {
            operations.add(operation("set_volume", "设置音量，0 为静音；不会自动恢复旧音量",
                    Map.of("value", Map.of("type", "int", "required", true, "min", 0, "max", 100)),
                    "成功表示终端已确认音量设置"));
        }
        if (schema.action("system.brightness.set") != null) {
            operations.add(operation("set_brightness", "设置屏幕亮度，不会自动恢复旧亮度",
                    Map.of("value", Map.of("type", "int", "required", true, "min", 0, "max", 100)),
                    "成功表示终端已确认亮度设置"));
        }
        if (CapabilityPackaging.supports(capabilities, "ui.show") && sectionTypes(schema).contains("text_section")) {
            operations.add(operation("show_idle", "显示普通等待页；替换画面但不清除业务配置、不停止业务运行",
                    Map.of(), CONFIRM_VIEW));
        }
        if (schema.action("display.resource.show") != null && schema.action("display.resource.show").usableInRequest()
                && schema.events() != null && schema.events().contains("display.resource.state")) {
            operations.add(operation("show_material", "显示已同步素材图片，无在线回退", Map.of("resourceId", Map.of("type", "string", "required", true)), "确认终端 displayed"));
        }
        if (schema.action("audio.resource.play") != null && schema.action("audio.resource.play").usableInRequest()
                && schema.action("audio.resource.stop") != null && schema.action("audio.resource.stop").usableInRequest()
                && schema.events() != null && schema.events().contains("audio.resource.state")) {
            operations.add(operation("play_material", "播放已同步素材音频，不替换其他音频", Map.of("resourceId", Map.of("type", "string", "required", true)),
                    "成功仅表示请求被接受，返回 playbackId；使用 get_material_playback 查询实际完成"));
            operations.add(operation("stop_material_audio", "停止当前会话自己发起的素材音频", Map.of("playbackId", Map.of("type", "string", "required", true)), "确认终端 stopped"));
            operations.add(operation("get_material_playback", "查询当前会话素材播放记录", Map.of("playbackId", Map.of("type", "string", "required", true)), "返回播放记录状态，不将缺失记录当作完成"));
        }
        return operations;
    }

    /** 灯光参数：设备声明了约束就用声明的（§4.2 以实际契约内容为准），否则用协议默认值。 */
    private Map<String, Object> lightParams(CapabilitySchemaV2 schema) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("r", lightParam(schema, "r", 0, 255));
        params.put("g", lightParam(schema, "g", 0, 255));
        params.put("b", lightParam(schema, "b", 0, 255));
        params.put("brightness", lightParam(schema, "brightness", 0, 100));
        params.put("mode", Map.of("type", "enum", "required", false, "default", "solid",
                "values", List.of("solid", "blink", "breathe", "rainbow", "chase")));
        return params;
    }

    private Map<String, Object> lightParam(CapabilitySchemaV2 schema, String name, int defaultMin, int defaultMax) {
        CapabilitySchemaV2.ActionSpec spec = schema.action(ACTION_LIGHT_ON);
        CapabilitySchemaV2.ParamSpec declared = spec == null ? null : spec.param(name);
        Map<String, Object> param = new LinkedHashMap<>();
        param.put("type", "int");
        param.put("required", true);
        param.put("min", declared != null && declared.min() != null ? declared.min() : defaultMin);
        param.put("max", declared != null && declared.max() != null ? declared.max() : defaultMax);
        return param;
    }

    private Map<String, Object> operation(String name, String description, Map<String, Object> params,
                                          String confirmation) {
        Map<String, Object> operation = new LinkedHashMap<>();
        operation.put("name", name);
        operation.put("toolName", switch (name) {
            case "tone" -> "play_tone";
            case "light" -> "set_light";
            default -> name;
        });
        operation.put("description", description);
        operation.put("params", params);
        operation.put("confirmation", confirmation);
        String path = switch (name) {
            case "tone" -> "tone";
            case "light_off" -> "light/off";
            case "show_page" -> "page";
            case "show_image" -> "image";
            case "show_material" -> "material/image";
            case "play_material" -> "material/audio";
            case "get_material_playback" -> "material/audio/{playbackId}";
            case "stop_material_audio" -> "material/audio/{playbackId}/stop";
            case "play_audio" -> "audio";
            case "draw_canvas" -> "canvas";
            case "preview_canvas" -> "canvas/preview";
            case "set_volume" -> "volume";
            case "set_brightness" -> "brightness";
            case "show_idle" -> "idle";
            default -> name;
        };
        boolean binary = Set.of("play_audio", "show_image").contains(name);
        operation.put("http", Map.of("method", "get_material_playback".equals(name) ? "GET" : "POST", "path", "/devices/{deviceId}/" + path,
                "contentType", binary ? "multipart/form-data" : "application/json"));
        Map<String, Object> example = switch (name) {
            case "show_material", "play_material" -> Map.of("resourceId", "<list_materials 返回的素材 ID>");
            case "get_material_playback", "stop_material_audio" -> Map.of("playbackId", "<play_material 返回的播放 ID>");
            case "speak" -> Map.of("text", "代码开发已完成");
            case "tone" -> Map.of("tone", "short");
            case "light" -> Map.of("r", 0, "g", 255, "b", 0, "brightness", 25);
            case "set_volume" -> Map.of("value", 0);
            case "set_brightness" -> Map.of("value", 50);
            case "draw_canvas", "preview_canvas" -> Map.of("text", "(^_^)", "resolution",128,"colorBits",4);
            case "show_page" -> Map.of("sectionType", "text_section", "fields", pageExamples().get("text_section"));
            default -> Map.of();
        };
        if (!binary) {
            operation.put("httpExampleBody", example);
            Map<String, Object> arguments = new LinkedHashMap<>(example);
            arguments.put("deviceId", "<从 list_devices 获取的设备 ID>");
            operation.put("mcpExample", Map.of("name", operation.get("toolName"), "arguments", arguments));
        } else {
            operation.put("fileInput", Map.of("httpField", "file",
                    "mcpField", name.equals("play_audio") ? "audio" : "image",
                    "mcpEncoding", "原始文件字节的标准 base64，不含 data: 前缀；frames 是有序字符串数组"));
        }
        return operation;
    }

    private List<String> sectionTypes(CapabilitySchemaV2 schema) {
        if (schema.surface() == null || schema.surface().ui() == null
                || schema.surface().ui().sectionTypes() == null) {
            return List.of();
        }
        return List.copyOf(schema.surface().ui().sectionTypes());
    }

    private Map<String, Object> surfaceOf(CapabilitySchemaV2.Surface surface) {
        Map<String, Object> projection = new LinkedHashMap<>();
        if (surface == null) {
            return projection;
        }
        if (surface.screen() != null) {
            projection.put("screen", Map.of(
                    "width", surface.screen().width(),
                    "height", surface.screen().height(),
                    "touch", surface.screen().touch()));
        }
        if (surface.ui() != null) {
            Map<String, Object> ui = new LinkedHashMap<>();
            ui.put("sectionTypes", surface.ui().sectionTypes() == null
                    ? List.of() : List.copyOf(surface.ui().sectionTypes()));
            ui.put("viewModes", surface.ui().viewModes() == null
                    ? List.of() : List.copyOf(surface.ui().viewModes()));
            ui.put("menuNativeInput", surface.ui().menuNativeInput());
            Map<String, UiTemplateCatalog.Template> sections = new LinkedHashMap<>();
            if (surface.ui().sectionTypes() != null) {
                surface.ui().sectionTypes().stream().sorted().forEach(type ->
                        templates.get(type).ifPresent(template -> sections.put(type, template)));
            }
            ui.put("sections", sections);
            Map<String, Object> examples = new LinkedHashMap<>();
            sections.keySet().forEach(type -> {
                if (pageExamples().containsKey(type)) examples.put(type, pageExamples().get(type));
            });
            ui.put("examples", examples);
            ui.put("stringLengthUnit", "UTF-8 bytes；中文通常每字 3 bytes，不能把字节上限当字符上限");
            ui.put("rendering", "整屏替换，不追加；优先短标题和短正文，字段合法不保证所有内容均在一屏可见。显示成功不是业务执行完成。");
            ui.put("menuInteraction", "菜单选择通过 menu_select 工作流启用；菜单项使用 label/value，平台签发 token；普通 show_content 不创建菜单处理器。");
            projection.put("ui", ui);
        }
        if (surface.image() != null) {
            Map<String, Object> image = new LinkedHashMap<>();
            if (surface.image().maxBytes() != null) image.put("maxBytes", surface.image().maxBytes());

            projection.put("image", image);
        }
        if (surface.canvas() != null) {
            Map<String, Object> canvas = new LinkedHashMap<>();
            if (surface.canvas().resolutions() != null) canvas.put("resolutions", surface.canvas().resolutions());
            if (surface.canvas().colorBits() != null) canvas.put("colorBits", surface.canvas().colorBits());
            if (surface.canvas().maxFps() != null) canvas.put("maxFps", surface.canvas().maxFps());
            canvas.put("resolutions", surface.canvas().resolutions() == null ? List.of() : surface.canvas().resolutions().stream()
                    .filter(r -> List.of("16x16","32x32","64x64","128x128").contains(r)).toList());
            canvas.put("colorBits", surface.canvas().colorBits() == null ? List.of() : surface.canvas().colorBits().stream().filter(b -> Set.of(1,2,4).contains(b)).toList());
            canvas.put("defaultResolution",128); canvas.put("defaultColorBits",4);
            canvas.put("resampling","nearest_neighbor");
            canvas.put("semantics","自由绘制；默认单帧静态。text 与 commands 可组合，多帧 frames 与顶层内容互斥，单帧不传 fps。");
            canvas.put("textPolicy", "原文字面渲染、黑底白字、居中、显式换行；不自动折行，最小字号8；缺字 missing_glyphs、放不下 text_overflow，均不发送终端。");
            canvas.put("commands",Map.of(
                    "pixel",Map.of("required",List.of("type","x","y")),
                    "line",Map.of("required",List.of("type","x","y","x2","y2")),
                    "rect",Map.of("required",List.of("type","x","y","width","height"),"optional",List.of("fill")),
                    "circle",Map.of("required",List.of("type","x","y","radius"),"optional",List.of("fill"))));
            canvas.put("coordinatePolicy","整数逻辑坐标，左上为(0,0)，图形必须完整在画布内；color 可选 #RRGGBB 默认白，fill 默认false；先 commands 后 text。");
            canvas.put("examples",List.of(
                    Map.of("text","(^_^)","resolution",128,"colorBits",4),
                    Map.of("resolution",32,"commands",List.of(Map.of("type","rect","x",4,"y",4,"width",24,"height",24,"color","#00FF00","fill",true))),
                    Map.of("resolution",128,"fps",2,"frames",List.of(Map.of("text","(^_^)"),Map.of("text","(-_-)")))));
            projection.put("canvas", canvas);
        }
        if (surface.audio() != null) {
            Map<String, Object> audio = new LinkedHashMap<>();
            if (surface.audio().formats() != null) audio.put("formats", surface.audio().formats());
            if (surface.audio().sampleRate() != null) audio.put("sampleRate", surface.audio().sampleRate());
            if (surface.audio().maxBufferBytes() != null) {
                audio.put("maxBufferBytes", surface.audio().maxBufferBytes());
            }
            projection.put("audio", audio);
        }
        return projection;
    }

    /** Minimal examples, limited to templates actually advertised by each device. */
    private static Map<String, Map<String, Object>> pageExamples() {
        return Map.of(
                "text_section", Map.of("title", "任务完成", "text", "代码开发已完成"),
                "status_section", Map.of("title", "运行状态", "value", "正常", "description", "设备已连接"),
                "metrics_section", Map.of("title", "设备指标", "items", List.of(
                        Map.of("label", "温度", "value", "25", "unit", "C"),
                        Map.of("label", "进度", "value", "80", "unit", "%"))),
                "chart_section", Map.of("title", "变化趋势", "chart_type", "line", "series", List.of(
                        Map.of("points", List.of(0, 10, 5, 20)), Map.of("points", List.of(5, 8, 12, 16)))),
                "distribution_section", Map.of("title", "占比分布", "chart_type", "donut", "values", List.of(30, 70)),
                "gauge_section", Map.of("title", "完成进度", "value", 75, "min", 0, "max", 100),
                "menu_section", Map.of("title", "功能菜单", "items", List.of(
                        Map.of("label", "查看状态", "token", "view-status"))));
    }

    /** 稳定序列化 → SHA-256 → {@code cap_} + 前 24 位 hex（§4.2）。 */
    private String profileIdOf(Map<String, Object> content) {
        try {
            byte[] json = canonical.writeValueAsBytes(content);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(json);
            return "cap_" + HexFormat.of().formatHex(digest).substring(0, 24);
        } catch (java.io.IOException | NoSuchAlgorithmException failure) {
            throw new IllegalStateException("能力档案序列化失败", failure);
        }
    }

    /**
     * 一份对外能力档案。
     *
     * @param profileId 内容 hash 标识，多台同能力设备共享
     * @param content   能力与 UI 契约（含 operations 与 surface），JSON 可直接序列化
     */
    public record Profile(String profileId, Map<String, Object> content) {

        public Map<String, Object> document(String scope) {
            if ("all".equals(scope)) return document();
            Map<String,Object> result = new LinkedHashMap<>(); result.put("profileId",profileId);result.put("scope",scope);
            result.put("sceneAccess", content.get("sceneAccess"));
            if ("operations".equals(scope)) result.put("operations",content.get("operations"));
            else if (List.of("ui","audio","image","canvas").contains(scope)) {
                Map<?,?> surface = (Map<?,?>) content.get("surface");
                result.put("surface", surface.containsKey(scope) ? Map.of(scope,surface.get(scope)) : Map.of());
            } else throw new IllegalArgumentException("未知 scope");
            return result;
        }

        /** HTTP 响应形态：profileId 平铺到顶层。 */
        public Map<String, Object> document() {
            Map<String, Object> document = new LinkedHashMap<>();
            document.put("profileId", profileId);
            document.putAll(content);
            return document;
        }
    }
}
