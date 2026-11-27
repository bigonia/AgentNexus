package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.sdui.resource.creation.CreationLibraryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reusable platform content; terminal resource deployment remains type-specific. */
@Service
@RequiredArgsConstructor
public class AgentCreationToolService {
    private final CreationLibraryService library;
    private final AgentPresentationService presentation;

    public List<Map<String, Object>> tools(boolean authoring) {
        var tools = new java.util.ArrayList<Map<String, Object>>();
        tools.add(tool("list_creations", "按类型分页查找可复用作品，每页8项摘要，不展开内容。Lua模块使用 page_list_modules，图片音频使用 list_materials。", object(Map.of("kind", kind(), "page", integer(0, 1000000))), true));
        tools.add(tool("get_creation", "读取一个作品的完整内容和固定版本；creationId 不随后续编辑变化。", object(Map.of("creationId", text(36)), "creationId"), true));
        tools.add(tool("preview_creation", "预览已保存作品，不下发设备。Canvas使用实际设备渲染；灯效返回时间线颜色，不保证实物亮度或位置。", object(Map.of("creationId", text(36), "deviceId", text(128)), "creationId"), true));
        tools.add(tool("use_creation", "按固定 creationId 使用作品。Canvas走现有展示；灯效展开为一次序列命令，仅以原有回执确认，不查询状态或通知结束。当前进程操作记录有效期内相同 requestId 不重复执行；重启或过期后不可盲目重放。", useSchema(), false));
        if (authoring) {
            tools.add(tool("get_creation_contract", "只展开指定类型的创作契约；优先复用作品。Canvas和灯效共享作品管理，各自使用独立内容格式和执行方式。", object(Map.of("kind", kind()), "kind"), true));
            tools.add(tool("save_creation", "完整校验后保存不可变作品版本，不操作设备。修改使用新的 requestId，可传 derivedFrom 保留来源；原 creationId 始终不变。保存不证明目标设备可执行，使用时再按设备能力校验。", object(Map.of("requestId", text(128), "title", text(200), "kind", kind(), "content", Map.of("type", "object"), "derivedFrom", text(36)), "requestId", "title", "kind", "content"), false));
        }
        return tools;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> execute(String name, Map<String, Object> args, boolean authoring) {
        var tool = tools(authoring).stream().filter(t -> name.equals(t.get("name"))).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("作品操作不存在或未授权"));
        AgentInputValidator.validate(args, (Map<?, ?>) tool.get("inputSchema"), "arguments");
        if (name.equals("get_creation_contract")) {
            String kind = (String) args.get("kind");
            return Map.of("ok", true, "kind", kind, "contentSchema", kind.equals("canvas") ? AgentPresentationService.canvasSchema() : AgentLightSequenceService.schema(),
                    "rules", kind.equals("canvas") ? "默认单帧；先 preview_canvas，再保存；设备使用前再次校验尺寸和帧率。" : "repeat默认1，0无限，负数非法；brightness默认100；end_action默认hold；每帧全部灯珠，时长和灯数使用前按设备上报限制校验。",
                    "storage", "每个creationId是不可变版本，平台保存内容，不要求设备持久化作品。单件最多256 KiB。修改另存，可传derivedFrom。");
        }
        if (name.equals("save_creation")) return Map.of("ok", true, "creation", library.save((String) args.get("requestId"), (String) args.get("title"), (String) args.get("kind"), (Map<String, Object>) args.get("content"), (String) args.get("derivedFrom")));
        if (name.equals("list_creations")) return library.list((String) args.get("kind"), ((Number) args.getOrDefault("page", 0)).intValue());
        var creation = library.require((String) args.get("creationId"));
        if (name.equals("get_creation")) return Map.of("ok", true, "creation", library.view(creation, true));
        if (name.equals("preview_creation") && creation.getKind().equals("light_sequence"))
            return Map.of("ok", true, "creation", library.view(creation, true), "confirmation", "preview_only", "preview", "按帧顺序展示pixels；duration_ms为每帧完整保持时长，不插值；物理位置以板型定义为准。");
        if (name.equals("use_creation")) {
            if (creation.getKind().equals("canvas") && (args.containsKey("repeat") || args.containsKey("brightness")))
                throw new IllegalArgumentException("Canvas作品不接受灯效播放参数");
            if (creation.getKind().equals("light_sequence") && args.containsKey("durationSeconds"))
                throw new IllegalArgumentException("灯效使用帧时长和repeat，不接受durationSeconds");
            return presentation.executeCreationUse(args, creation.getKind(), creation.getId(), creation.getSha256());
        }
        var input = new LinkedHashMap<String, Object>();
        if (args.containsKey("deviceId")) input.put("deviceId", args.get("deviceId"));
        input.put("canvas", creation.getContent());
        var result = new LinkedHashMap<>(presentation.execute("preview_canvas", input));
        result.put("creationId", creation.getId()); result.put("contentSha256", creation.getSha256());
        return result;
    }

    static Map<String, Object> useSchema() {
        return object(Map.of("creationId", text(36), "deviceId", text(128), "requestId", text(128), "repeat", integer(0, 65535),
                "brightness", integer(0, 100), "durationSeconds", integer(0, 3600)), "creationId", "requestId");
    }

    private static Map<String, Object> kind() { return Map.of("type", "string", "enum", List.of("canvas", "light_sequence")); }
    private static Map<String, Object> integer(int min, int max) { return Map.of("type", "integer", "minimum", min, "maximum", max); }
    private static Map<String, Object> text(int max) { return Map.of("type", "string", "minLength", 1, "maxLength", max); }
    private static Map<String, Object> object(Map<String, Object> fields, String... required) { return Map.of("type", "object", "properties", fields, "required", List.of(required), "additionalProperties", false); }
    private static Map<String, Object> tool(String name, String description, Map<String, Object> schema, boolean readOnly) {
        return Map.of("name", name, "description", description, "inputSchema", schema, "outputSchema", AgentToolTransport.outputSchema(), "annotations", Map.of("readOnlyHint", readOnly, "destructiveHint", !readOnly, "openWorldHint", false));
    }
}
