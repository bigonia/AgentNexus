package com.zwbd.agentnexus.sdui.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Use-oriented Agent contract. No business authoring, deployment or client-managed scene state. */
@Service
@RequiredArgsConstructor
public class AgentPresentationService {
    private final AgentDeviceService devices;
    private final AgentProfileService profiles;
    private final AgentOperationService operations;
    private final TerminalSceneService scenes;
    private final TerminalSceneRegistry registry;
    private final AgentPresentationOperations pending;
    private final AgentContentService content;
    private final ResourceCatalogService materials;
    private final AgentMaterialPreparationService preparation;
    private final ObjectMapper mapper;
    private final AgentUserService users;
    private final AgentLightSequenceService lightSequences;

    private static final Set<String> READ_ONLY = Set.of("list_devices", "get_display_options", "get_notification_options",
            "list_materials", "get_operation", "get_playback", "preview_canvas", "get_product_info", "get_current_user", "get_device");

    public List<Map<String, Object>> tools() {
        var tools = new ArrayList<Map<String, Object>>();
        tools.add(tool("get_product_info", "了解产品、首次认领步骤、可用能力与使用限制。新用户可先调用本工具。", object(Map.of(), List.of())));
        tools.add(tool("get_current_user", "查看当前凭据所属用户的标识、名称与设备数量。", object(Map.of(), List.of())));
        tools.add(tool("update_user_name", "修改当前用户的显示名称，不改变资源归属。", object(Map.of("name", text(100)), List.of("name"))));
        tools.add(tool("claim_device", "凭用户提供的6位绑定码认领在线未绑定终端；一名用户可认领多台。重复提交相同码可找回成功结果。设备长期归属于用户，离线或撤销 Token 不解绑。",
                object(Map.of("claimCode", text(6), "name", text(100)), List.of("claimCode"))));
        tools.add(tool("get_device", "查看自己的设备详情和离线设备的最后已知信息；历史数据应结合上报时间解读。",
                object(Map.of("deviceId", id()), List.of("deviceId"))));
        tools.add(tool("release_device", "解除自己的设备归属并撤销旧控制权。需要用户明确要求转交或解绑时使用；清除画面请用 clear_display。重新认领需要新绑定码。",
                object(Map.of("deviceId", id(), "confirm", Map.of("type", "boolean", "enum", List.of(true))), List.of("deviceId", "confirm"))));
        tools.add(tool("list_devices", "设备：查看当前用户长期持有的设备，包括离线设备、最后在线时间及认领时间。不会列出其他用户或未绑定设备。", object(Map.of(), List.of())));
        tools.add(tool("get_display_options", "展示：按需查询目标设备支持的内容格式。format=ui 默认只列模板名称；传 sectionType 获取单个模板字段和示例。普通文字无需先查询。",
                object(Map.of("deviceId", id(), "format", enumeration("ui", "image", "canvas"), "sectionType", id()), List.of("format"))));
        tools.add(tool("set_volume", "设备音量 volume：直接设置全局音量0～100，0为静音。先按用户要求设置并查询 get_operation 确认，再播放声音；不会播放测试音，不自动恢复旧值。当前固件不支持音量读回，ACK只证明设置获终端确认。",
                mutation(Map.of("value", integer(0, 100)), List.of("value"))));
        tools.add(tool("get_notification_options", "通知：按需查询设备支持的播报、提示音、灯光及音量控制能力。",
                object(Map.of("deviceId", id()), List.of())));
        tools.add(tool("show_content", "展示：直接显示文字、模板 UI、图片或 Canvas，同设备后续调用更新整屏。text/ui 可声明 pageId 和 backPageId；上一级须已显示，短按 C 返回。省略时更新当前页面，状态模板不新增页面。首页内容持续保留；其他页面默认展示10秒。图片使用 resourceId，或通过 upload_file／HTTP /files 获得 fileId。",
                mutation(displayContentSchema("type", enumeration("text", "ui", "image", "canvas"), "title", text(200), "text", text(4000),
                        "sectionType", id(), "fields", Map.of("type", "object"), "fileId", id(), "resourceId", id(),
                        "canvas", Map.of("type", "object", "description", "仅自由绘制时使用；先按需读取get_display_options(format=canvas)或get_creation_contract(kind=canvas)，不猜测绘图字段"), "durationSeconds", integer(1, 3600), "pageId", text(64), "backPageId", text(64)), List.of("type"))));
        tools.add(tool("preview_canvas", "展示：预览 Canvas，不发送终端。内容格式同 show_content.canvas。",
                object(Map.of("deviceId", id(), "canvas", canvasSchema()), List.of("canvas"))));
        tools.add(tool("clear_display", "展示：清除当前账号共享的展示，恢复设备主页面；不会停止业务或音频。",
                mutation(Map.of(), List.of())));
        var display = object(Map.of("title", text(200), "text", text(4000)), List.of("text"));
        tools.add(tool("notify", "通知：一次组合 display、speech、tone、audio、light，至少选择一个。声音三种来源互斥。按通道报告结果，部分成功不视为全部成功。屏幕默认3秒后恢复主页面；灯光提示后关闭，不改设备全局音量。",
                mutation(Map.of("display", display, "speech", text(500), "tone", enumeration("short", "double", "low"),
                        "audio", object(Map.of("fileId", id(), "resourceId", id()), List.of()), "light", lightSchema(),
                        "durationSeconds", integer(1, 30)), List.of())));
        tools.add(tool("speak", "通知：直接播报文字；平台完成合成和播放。终端接收音频不代表扬声器已播放完毕。",
                mutation(Map.of("text", text(500)), List.of("text"))));
        tools.add(tool("set_light", "直接设置颜色和预设效果并保持；复杂逐灯动画按需发现 play_light_sequence，已有作品使用 use_creation。只取得现有终端回执。",
                mutation(Map.of("r", integer(0, 255), "g", integer(0, 255), "b", integer(0, 255), "brightness", integer(0, 100), "mode", enumeration("solid", "blink", "breathe", "rainbow", "chase")), List.of("r", "g", "b"))));
        tools.add(tool("light_off", "停止全部灯光效果并熄灭，沿用现有命令回执。", mutation(Map.of(), List.of())));
        tools.add(tool("set_light_frame", "高级自定义：一次设置全部灯珠颜色并保持，校验灯数后走原有命令回执。",
                mutation(Map.of("frame", AgentLightSequenceService.frameSchema()), List.of("frame"))));
        tools.add(tool("stop_light_sequence", "停止正在运行的自定义序列，end_action=hold/off，默认hold；无运行序列时不改变输出，即使指定off。无条件关灯使用light_off。",
                mutation(Map.of("end_action", enumeration("hold", "off")), List.of())));
        tools.add(tool("play_light_sequence", "高级自定义：完整校验所有帧和设备限制后，一次下发序列。repeat默认1，0无限，负数非法；不查询灯光状态，不发送播放结束通知。可先保存为作品反复使用。",
                mutation(Map.of("sequence", AgentLightSequenceService.schema()), List.of("sequence"))));
        tools.add(tool("list_materials", "素材：查找可复用图片或音频。返回 resourceId、名称和类型，可直接用于展示或通知，平台自动准备。",
                object(Map.of("type", enumeration("image", "audio")), List.of())));
        tools.add(tool("upload_file", "素材：通过 MCP 导入已有文件的标准 base64，最多256 KiB，返回 fileId，30分钟有效，可直接展示或 add_material。不要编造二进制内容；大文件用 HTTP /files 上传（最多16 MiB）。",
                object(Map.of("filename", text(200), "contentBase64", text(349528)), List.of("filename", "contentBase64"))));
        tools.add(tool("add_material", "素材：将 upload_file 或 HTTP /files 导入的文件保存为可复用素材。支持 PNG/JPEG 图片、WAV/MP3 音频，不需要 Agent 转码。",
                mutationWithoutDevice(Map.of("fileId", id(), "type", enumeration("image", "audio"), "title", text(200)), List.of("fileId", "type", "title"))));
        tools.add(tool("delete_material", "素材：删除平台素材，已部署业务引用或正在传输时拒绝。不会删除设备 SD 卡文件。",
                mutationWithoutDevice(Map.of("resourceId", id()), List.of("resourceId"))));
        tools.add(tool("prepare_material", "素材：提前把已有素材准备到设备；内部完成同步与清单核对，无需调用部署工具。",
                mutation(Map.of("resourceId", id()), List.of("resourceId"))));
        tools.add(tool("get_operation", "查询耗时操作与组合通知的逐通道结果。succeeded 仅表示取得各通道声明的确认，不统一承诺物理播放结束。记录在当前进程保留24小时；响应丢失可用 requestId 查询，不要求设备仍在线；operationId/requestId 只选一个。",
                object(Map.of("operationId", id(), "requestId", text(128)), List.of())));
        tools.add(tool("cancel_operation", "请求停止尚未执行的后续步骤。已发送内容不撤回，共享同步不被取消；使用 stop_playback 停止当前账号的本地素材音频。",
                object(Map.of("operationId", id()), List.of("operationId"))));
        tools.add(tool("get_playback", "查询当前账号共享的本地音频素材状态。playbackId 来自通知 audio 通道结果。",
                object(Map.of("deviceId", id(), "playbackId", id()), List.of("deviceId", "playbackId"))));
        tools.add(tool("stop_playback", "停止当前账号共享的本地素材播放，只有收到停止确认才报告已停止。",
                mutation(Map.of("playbackId", id()), List.of("playbackId"))));
        return List.copyOf(tools);
    }

    public Map<String, Object> execute(String name, Map<String, Object> input) {
        return execute(name, input, Map.of());
    }

    Map<String, Object> executeCreationUse(Map<String, Object> input, String kind, String creationId, String sha256) {
        return execute("use_creation", input, Map.of("creationId", creationId, "creationKind", kind, "contentSha256", sha256));
    }

    private Map<String, Object> execute(String name, Map<String, Object> input, Map<String, Object> provenance) {
        var definition = name.equals("use_creation") ? tool("use_creation", "使用固定版本作品", AgentCreationToolService.useSchema())
                : tools().stream().filter(t -> name.equals(t.get("name"))).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("未知工具：" + name));
        if (name.equals("use_creation") && !provenance.containsKey("creationKind")) throw new IllegalArgumentException("请通过作品使用入口调用");
        AgentInputValidator.validate(input, (Map<?, ?>) definition.get("inputSchema"), "arguments");
        // Own immutable copy: callers cannot mutate queued requests or retry comparisons.
        Map<String, Object> args = mapper.convertValue(mapper.valueToTree(input), Map.class);
        switch (name) {
            case "upload_file": {
                byte[] bytes;
                try { bytes = java.util.Base64.getDecoder().decode((String) args.get("contentBase64")); }
                catch (IllegalArgumentException e) { throw new IllegalArgumentException("contentBase64 必须为标准 base64，不含 data: 前缀"); }
                if (bytes.length == 0 || bytes.length > 256 * 1024) throw new IllegalArgumentException("MCP 文件大小必须为1字节至256 KiB；大文件用 HTTP /files");
                try { return content.upload((String) args.get("filename"), new java.io.ByteArrayInputStream(bytes)); }
                catch (java.io.IOException e) { throw new IllegalStateException("文件导入失败", e); }
            }
            case "get_product_info": return users.introduction();
            case "get_current_user": return users.current();
            case "update_user_name": return users.rename((String) args.get("name"));
            case "claim_device": return users.claim((String) args.get("claimCode"), (String) args.get("name"));
            case "get_device": return users.device((String) args.get("deviceId"));
            case "release_device": return users.release((String) args.get("deviceId"));
            case "list_devices": return Map.of("ok", true, "devices", devices.listDevices());
            case "get_display_options": return displayOptions(device(args), (String) args.get("format"), (String) args.get("sectionType"));
            case "get_notification_options": return notificationOptions(device(args));
            case "list_materials": return Map.of("ok", true, "materials", materials.list((String) args.get("type")).stream().filter(r -> com.zwbd.agentnexus.sdui.resource.catalog.SdrResourceCodec.isImage(r.type()) || "pcm_s16le".equals(r.type())).map(this::materialView).toList());
            case "get_operation": {
                if (args.containsKey("operationId") == args.containsKey("requestId"))
                    throw new IllegalArgumentException("operationId 和 requestId 必须且只能提供一个");
                return args.containsKey("operationId") ? pending.get((String) args.get("operationId"))
                        : pending.findRequest((String) args.get("requestId"));
            }
            case "cancel_operation": return pending.cancel((String) args.get("operationId"));
            case "get_playback": {
                String device = device(args);
                return scenes.presentationControl(device, () -> result(operations.controlMaterialPlayback("agent", device, (String) args.get("playbackId"), false)));
            }
            case "preview_canvas": return result(operations.drawCanvas("agent", device(args), map(args.get("canvas")), true));
            default: break;
        }
        validateIntent(name, args);
        if (!Set.of("add_material", "delete_material").contains(name)) args.put("deviceId", device(args));
        args.putAll(provenance);
        return pending.submit(name, args, () -> {
            if (name.equals("speak") || name.equals("stop_playback")
                    || name.equals("show_content") && Set.of("audio", "speech").contains(args.get("type")))
                operations.signalPlaybackReplacement((String) args.get("deviceId"));
        }, job -> switch (name) {
            case "use_creation" -> scenes.presentation((String) args.get("deviceId"), () -> {
                String device = (String) args.get("deviceId"), kind = (String) args.get("creationKind");
                var overrides = new LinkedHashMap<String, Object>();
                for (String key : List.of("repeat", "brightness")) if (args.containsKey(key)) overrides.put(key, args.get(key));
                com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher.SavedView previous = null;
                var outcome = operations.useCreation("agent", device, (String) args.get("creationId"), kind, overrides, job::checkpoint);
                job.checkpoint();
                if (outcome.ok() && kind.equals("canvas")) scenes.presentationLifetime(device, ((Number) args.getOrDefault("durationSeconds", 10)).intValue(), previous);
                return result(outcome);
            });
            case "show_content" -> show(args, job);
            case "clear_display" -> {
                scenes.clearPresentation((String) args.get("deviceId"));
                yield Map.of("ok", true, "confirmation", "display_cleared");
            }
            case "set_volume" -> {
                var response = result(operations.setVolume("agent", (String) args.get("deviceId"), number(args, "value")));
                response.put("requestedValue", args.get("value"));
                response.put("readbackSupported", false);
                yield response;
            }
            case "set_light" -> scenes.lightPresentation((String) args.get("deviceId"), () -> result(operations.light("agent", (String) args.get("deviceId"), number(args, "r"), number(args, "g"), number(args, "b"), ((Number) args.getOrDefault("brightness", 100)).intValue(), (String) args.getOrDefault("mode", "solid"))));
            case "light_off" -> scenes.lightPresentation((String) args.get("deviceId"), () -> result(operations.lightOff("agent", (String) args.get("deviceId"))));
            case "set_light_frame" -> scenes.lightPresentation((String) args.get("deviceId"), () -> {
                var frame = map(args.get("frame"));
                lightSequences.preflightFrame((String) args.get("deviceId"), frame);
                job.checkpoint();
                return result(operations.setLightFrame("agent", (String) args.get("deviceId"), frame));
            });
            case "stop_light_sequence" -> scenes.lightPresentation((String) args.get("deviceId"), () -> result(operations.stopLightSequence("agent", (String) args.get("deviceId"), (String) args.getOrDefault("end_action", "hold"))));
            case "play_light_sequence" -> scenes.lightPresentation((String) args.get("deviceId"), () -> {
                var sequence = map(args.get("sequence"));
                lightSequences.preflight((String) args.get("deviceId"), sequence);
                job.checkpoint();
                return result(operations.playLightSequence("agent", (String) args.get("deviceId"), sequence));
            });
            case "notify" -> notify(args, job);
            case "speak" -> scenes.presentation((String) args.get("deviceId"), () -> result(operations.speak("agent", (String) args.get("deviceId"), (String) args.get("text"))));
            case "add_material" -> Map.of("ok", true, "material", materialView(content.save((String) args.get("fileId"), (String) args.get("type"), (String) args.get("title")).resource()));
            case "delete_material" -> {
                if (!materials.delete((String) args.get("resourceId"))) throw new IllegalArgumentException("素材不存在");
                yield Map.of("ok", true, "deleted", true, "terminalFilesDeleted", false);
            }
            case "prepare_material" -> { prepare((String) args.get("deviceId"), (String) args.get("resourceId"), job); yield Map.of("ok", true, "confirmation", "ready"); }
            case "stop_playback" -> scenes.presentationControl((String) args.get("deviceId"), () -> result(operations.controlMaterialPlayback("agent", (String) args.get("deviceId"), (String) args.get("playbackId"), true)));
            default -> throw new IllegalArgumentException("未知操作");
        });
    }

    private static Map<String, Object> displayContentSchema(Object... entries) {
        Map<String, Object> schema = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) schema.put((String) entries[i], entries[i + 1]);
        return schema;
    }

    private void validateIntent(String name, Map<String, Object> args) {
        if ("show_content".equals(name)) {
            String type = (String) args.get("type");
            Set<String> allowed = new java.util.HashSet<>(Set.of("deviceId", "requestId", "type", "durationSeconds"));
            allowed.addAll(switch (type) {
                case "text" -> Set.of("title", "text", "pageId", "backPageId");
                case "ui" -> Set.of("sectionType", "fields", "pageId", "backPageId");
                case "image" -> Set.of("fileId", "resourceId");
                default -> Set.of("canvas");
            });
            if (!allowed.containsAll(args.keySet())) throw new IllegalArgumentException("参数不适用于所选展示 type");
            if ("text".equals(type)) required(args, "text");
            if ("ui".equals(type)) {
                required(args, "sectionType"); required(args, "fields");
                if ("status_section".equals(args.get("sectionType")) && (args.containsKey("pageId") || args.containsKey("backPageId")))
                    throw new IllegalArgumentException("状态模板更新当前页面，不声明 pageId/backPageId");
            }
            if ("image".equals(type)) source(args);
            if ("canvas".equals(type)) required(args, "canvas");
        }
        if ("notify".equals(name)) {
            if (List.of("display", "speech", "tone", "audio", "light").stream().noneMatch(args::containsKey))
                throw new IllegalArgumentException("通知至少指定一个通道");
            if (List.of("speech", "tone", "audio").stream().filter(args::containsKey).count() > 1)
                throw new IllegalArgumentException("speech、tone、audio 只能选择一种声音来源");
            if (args.containsKey("audio")) source(map(args.get("audio")));
        }
    }

    private Map<String, Object> show(Map<String, Object> args, AgentPresentationOperations.Operation job) {
        String device = (String) args.get("deviceId");
        long revision = scenes.viewRevision(device);
        if (args.containsKey("resourceId")) {
            requireType((String) args.get("resourceId"), "image");
            prepare(device, (String) args.get("resourceId"), job);
        }
        job.checkpoint();
        return scenes.presentation(device, () -> {
            job.checkpoint();
            if (revision != scenes.viewRevision(device)) throw new IllegalArgumentException("页面已变化，旧展示请求不再覆盖当前页面");
            com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher.SavedView previous = null;
            AgentOperationService.AgentResult shown = switch ((String) args.get("type")) {
                case "text" -> operations.showPage("agent", device, "text_section", Map.of("title", args.getOrDefault("title", "Agent"), "text", args.get("text")), null, (String) args.get("pageId"), (String) args.get("backPageId"));
                case "ui" -> operations.showPage("agent", device, (String) args.get("sectionType"), map(args.get("fields")), null, (String) args.get("pageId"), (String) args.get("backPageId"));
                case "image" -> args.containsKey("resourceId") ? operations.showMaterial("agent", device, (String) args.get("resourceId"))
                        : operations.showImage("agent", device, temporaryFile((String) args.get("fileId")), "上传文件");
                case "canvas" -> operations.drawCanvas("agent", device, map(args.get("canvas")), false);
                default -> throw new IllegalArgumentException("未知展示类型");
            };
            if (shown.ok()) scenes.presentationLifetime(device, ((Number) args.getOrDefault("durationSeconds", 10)).intValue(), previous);
            return result(shown);
        });
    }

    private Map<String, Object> notify(Map<String, Object> args, AgentPresentationOperations.Operation job) {
        String device = (String) args.get("deviceId");
        var audio = map(args.getOrDefault("audio", Map.of()));
        if (audio.containsKey("resourceId")) {
            requireType((String) audio.get("resourceId"), "pcm_s16le");
            prepare(device, (String) audio.get("resourceId"), job);
        }
        job.checkpoint();
        return scenes.presentation(device, () -> {
            var channels = new LinkedHashMap<String, Object>();
            int seconds = ((Number) args.getOrDefault("durationSeconds", 3)).intValue();
            com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher.SavedView previous = null;
            if (args.containsKey("display")) {
                var view = map(args.get("display"));
                var shown = operations.showPage("agent", device, "text_section", Map.of("title", view.getOrDefault("title", "通知"), "text", view.get("text")), null);
                channels.put("display", result(shown));
                if (shown.ok()) scenes.presentationLifetime(device, seconds, previous);
            }
            boolean lit = false;
            String lightToken = null;
            if (!job.cancelRequested && args.containsKey("light")) {
                var light = map(args.get("light"));
                var outcome = operations.light("agent", device, number(light, "r"), number(light, "g"), number(light, "b"),
                        ((Number) light.getOrDefault("brightness", 30)).intValue(), (String) light.getOrDefault("mode", "blink"));
                channels.put("light", result(outcome));
                lit = outcome.ok();
                lightToken = (String) outcome.detail().get("lightToken");
            }
            try {
                if (!job.cancelRequested) {
                    if (args.containsKey("speech")) channels.put("audio", result(operations.speak("agent", device, (String) args.get("speech"))));
                    else if (args.containsKey("tone")) channels.put("audio", result(operations.tone("agent", device, (String) args.get("tone"))));
                    else if (args.containsKey("audio")) channels.put("audio", result(audio.containsKey("resourceId")
                            ? operations.playMaterial("agent", device, (String) audio.get("resourceId"))
                            : operations.playAudio("agent", device, temporaryFile((String) audio.get("fileId")), "上传文件")));
                }
            } finally {
                if (lit) {
                    try { TimeUnit.SECONDS.sleep(seconds); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    // A later RGB command invalidates this cleanup, including commands from other platform entry points.
                    channels.put("lightCleanup", result(operations.lightOffIfCurrent("agent", device, lightToken)));
                }
            }
            if (job.cancelRequested) channels.put("remaining", Map.of("ok", false, "reason", "后续通道已取消，已执行通道见结果"));
            boolean ok = channels.values().stream().map(AgentPresentationService::map).allMatch(c -> Boolean.TRUE.equals(c.get("ok")));
            return Map.of("ok", ok, "channels", channels);
        });
    }

    private void prepare(String device, String resourceId, AgentPresentationOperations.Operation operation) {
        operation.progress("preparing");
        preparation.prepare(device, resourceId, operation::checkpoint);
    }

    private String device(Map<String, Object> args) {
        if (args.get("deviceId") instanceof String id) {
            if (!devices.ownsDevice(id)) throw new IllegalArgumentException("设备不存在或不可访问");
            return id;
        }
        var online = devices.listDevices().stream().filter(d -> Boolean.TRUE.equals(d.get("online"))).toList();
        if (online.size() != 1) throw new IllegalArgumentException("请从 list_devices 选择 deviceId；仅一台在线设备时可省略");
        return (String) online.get(0).get("id");
    }

    private Map<String, Object> displayOptions(String device, String format, String sectionType) {
        var profile = profiles.profileOf(device).orElseThrow(() -> new IllegalArgumentException("设备能力尚未就绪"));
        var surface = map(profile.content().get("surface"));
        Map<String, Object> options = map(surface.getOrDefault(format, Map.of()));
        if (sectionType != null && !"ui".equals(format)) throw new IllegalArgumentException("sectionType 仅适用于 format=ui");
        if ("ui".equals(format)) {
            options = new LinkedHashMap<>(options);
            Map<String, Object> sections = map(options.remove("sections"));
            Map<String, Object> examples = map(options.remove("examples"));
            if (sectionType == null) {
                options.put("sectionTypes", sections.keySet().stream().sorted().toList());
                options.put("nextAction", "按 sectionType 读取单个模板字段，再 show_content(type=ui,sectionType,fields)");
            } else {
                if (!sections.containsKey(sectionType)) throw new IllegalArgumentException("设备未声明此 sectionType");
                options.put("sections", Map.of(sectionType, sections.get(sectionType)));
                if (examples.containsKey(sectionType)) options.put("examples", Map.of(sectionType, examples.get(sectionType)));
            }
            options.put("pageNavigation", Map.of("gesture", "短按 C 返回上一级；双击 A 选择应用", "fields", "pageId/backPageId 位于 show_content 或 display.section 顶层；仅原生非状态模板声明", "parent", "同场景已确认显示的页面；默认首页为 home", "updates", "省略标识更新当前页；状态模板不新增层级"));
            options.put("menuInteraction", "menu_section 通过 menu_select 工作流开放；items 使用 label/value，选择结果引用 event.value。普通 show_content 不创建菜单处理器。通过 nexus_discover(name=workflow_get_contract)，读取 section=example,example=menu。");
        }
        return Map.of("ok", true, "deviceId", device, "format", format, "options", options);
    }

    private Map<String, Object> notificationOptions(String device) {
        var profile = profiles.profileOf(device).orElseThrow(() -> new IllegalArgumentException("设备能力尚未就绪"));
        var available = ((List<?>) profile.content().getOrDefault("operations", List.of())).stream()
                .map(AgentPresentationService::map).map(o -> String.valueOf(o.get("name"))).collect(java.util.stream.Collectors.toSet());
        var notifyTool = tools().stream().filter(t -> "notify".equals(t.get("name"))).findFirst().orElseThrow();
        var parameters = map(map(notifyTool.get("inputSchema")).get("properties"));
        var channels = new LinkedHashMap<String, Object>();
        if (available.contains("show_page")) channels.put("display", Map.of("inputSchema", parameters.get("display"), "confirmation", "terminal_acknowledged"));
        if (available.contains("speak")) channels.put("speech", Map.of("inputSchema", parameters.get("speech"), "confirmation", "audio_received_not_playback_end"));
        if (available.contains("tone")) channels.put("tone", Map.of("inputSchema", parameters.get("tone"), "confirmation", "audio_received_not_playback_end"));
        if (available.contains("play_audio") || available.contains("play_material")) channels.put("audio", Map.of("inputSchema", parameters.get("audio"), "confirmation", "received_or_playback_started_not_ended"));
        if (available.contains("light")) channels.put("light", Map.of("inputSchema", parameters.get("light"), "confirmation", "terminal_acknowledged"));
        return Map.of("ok", true, "deviceId", device, "channels", channels,
                "customLight", lightSequences.options(device),
                "volumeControl", Map.of("supported", available.contains("set_volume"), "setOperation", "set_volume", "readbackSupported", false,
                        "notice", "设备全局音量；播放前按用户要求设置并等待 get_operation 成功。当前固件无音量读回，不能报告已测得当前值。"),
                "rules", List.of("通过 notify 提交以上通道，至少一个；speech、tone、audio 只选一个声音来源。",
                        "所有耗时操作提供唯一 requestId，按 operationId 查询结果；接收或开始播放不代表播放结束。"));
    }

    private Map<String, Object> materialView(ResourceCatalogService.ResourceView resource) {
        return Map.of("resourceId", resource.id(), "title", resource.title(), "type", com.zwbd.agentnexus.sdui.resource.catalog.SdrResourceCodec.isImage(resource.type()) ? "image" : "audio", "bytes", resource.size());
    }

    private void requireType(String resourceId, String expected) {
        String actual = materials.find(resourceId).orElseThrow(() -> new IllegalArgumentException("素材不存在")).resource().type();
        if (!("image".equals(expected) ? com.zwbd.agentnexus.sdui.resource.catalog.SdrResourceCodec.isImage(actual) : expected.equals(actual)))
            throw new IllegalArgumentException("素材类型与操作不匹配");
    }

    private byte[] temporaryFile(String id) {
        var file = content.require(id);
        if (file.bytes().length > 2 * 1024 * 1024) throw new IllegalArgumentException("直接展示或播放文件不得超过2 MiB；较大文件请先 add_material");
        return file.bytes();
    }

    private Map<String, Object> result(AgentOperationService.AgentResult result) {
        var value = new LinkedHashMap<String, Object>();
        value.put("ok", result.ok()); value.put("deviceId", result.deviceId());
        var detail = new LinkedHashMap<>(result.detail());
        detail.remove("lightToken");
        value.put("detail", detail);
        if (!result.ok()) { value.put("error", result.error()); value.put("reason", result.reason()); }
        else value.put("confirmation", result.detail().getOrDefault("confirmation",
                Set.of("speak", "tone", "play_audio").contains(result.operation()) ? "audio_received" : "terminal_acknowledged"));
        return value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) { return value instanceof Map<?, ?> values ? (Map<String, Object>) values : Map.of(); }
    private static int number(Map<String, Object> values, String key) { return ((Number) values.get(key)).intValue(); }
    private static void required(Map<String, Object> values, String key) { if (!values.containsKey(key)) throw new IllegalArgumentException("缺少参数 " + key); }
    private static void source(Map<String, Object> values) { if (values.containsKey("fileId") == values.containsKey("resourceId")) throw new IllegalArgumentException("fileId 与 resourceId 必须且只能提供一个"); }
    private static Map<String, Object> id() { return Map.of("type", "string", "minLength", 1, "maxLength", 128); }
    private static Map<String, Object> text(int max) { return Map.of("type", "string", "minLength", 1, "maxLength", max); }
    private static Map<String, Object> integer(int min, int max) { return Map.of("type", "integer", "minimum", min, "maximum", max); }
    private static Map<String, Object> enumeration(String... values) { return Map.of("type", "string", "enum", List.of(values)); }
    private static Map<String, Object> object(Map<String, Object> properties, List<String> required) { return Map.of("type", "object", "properties", properties, "required", required, "additionalProperties", false); }
    private static Map<String, Object> mutation(Map<String, Object> properties, List<String> required) {
        var all = new LinkedHashMap<>(properties); all.put("deviceId", id()); return mutationWithoutDevice(all, required);
    }
    private static Map<String, Object> mutationWithoutDevice(Map<String, Object> properties, List<String> required) {
        var all = new LinkedHashMap<>(properties);
        all.put("requestId", Map.of("type", "string", "minLength", 1, "maxLength", 128,
                "description", "本次意图的唯一请求标识；响应丢失时相同标识与相同参数找回原操作，勿换标识重复播放"));
        var mandatory = new ArrayList<>(required); mandatory.add("requestId");
        return object(all, mandatory);
    }
    private static Map<String, Object> lightSchema() {
        return object(Map.of("r", integer(0, 255), "g", integer(0, 255), "b", integer(0, 255), "brightness", integer(0, 100),
                "mode", enumeration("solid", "blink", "breathe")), List.of("r", "g", "b"));
    }
    public static Map<String, Object> canvasSchema() {
        return object(Map.of("text", text(500), "commands", Map.of("type", "array", "minItems", 1, "maxItems", 256, "items", Map.of("type", "object")),
                "resolution", Map.of("type", "integer", "enum", List.of(16, 32, 64, 128)),
                "colorBits", Map.of("type", "integer", "enum", List.of(1, 2, 4))), List.of());
    }
    private static Map<String, Object> tool(String name, String description, Map<String, Object> schema) {
        return Map.of("name", name, "description", description, "inputSchema", schema,
                "outputSchema", Map.of("type", "object", "properties", Map.of("ok", Map.of("type", "boolean")), "required", List.of("ok"), "additionalProperties", true),
                "annotations", Map.of("readOnlyHint", READ_ONLY.contains(name), "destructiveHint", !READ_ONLY.contains(name), "openWorldHint", false));
    }
}
