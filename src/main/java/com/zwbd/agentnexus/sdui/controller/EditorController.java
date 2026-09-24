package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.orchestration.contract.ActionCatalogService;
import com.zwbd.agentnexus.sdui.orchestration.edit.BusinessEditorService;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinitionCodec;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.ui.UiCatalog;
import com.zwbd.agentnexus.sdui.orchestration.validate.ValueTable;
import com.zwbd.agentnexus.sdui.section.SectionTypeCatalog;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 编辑器接口（M10）：给前端编辑器与（将来的）Agent 提供**稳定的编辑面**。
 *
 * <p>前端页面本身不在本仓库（§7.4），这里的交付形态是"能被外部调用的 HTTP 接口"。
 * 它与调试域（{@code DebugController}）的分工：调试域暴露"存储/校验/编译"这些底层事实，
 * 本控制器暴露"编辑器的实际操作"——环节、步骤、界面的增删改查，以及资源抽屉、一键插转换。</p>
 *
 * <p><b>保存不生效，部署才生效</b>（D3）：这里每次编辑都落库产生新版本，但只有 M8 的部署
 * 才把它推到设备。接口按可被 MCP 适配的形态设计（R10）——每个操作都是无状态的
 * {@code businessId + 操作参数}，不依赖会话。</p>
 *
 * <p>细粒度编辑的形态：每个端点接收"对哪个业务、哪个环节、什么内容"，返回"改成了什么 +
 * 版本号 + 校验结论"。下标、重复 key、位置这些容易错的东西收进平台侧，前端不自己拼 JSON。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/sdui/editor")
@RequiredArgsConstructor
public class EditorController {

    private final BusinessEditorService editor;
    private final ActionCatalogService actionCatalog;
    private final SectionTypeCatalog sectionTypes;

    // ── 环节 ────────────────────────────────────────────────────────────────

    /** 新增一个环节。body 即环节 JSON（{@code {key, entry?, steps[]}}）。 */
    @PostMapping("/businesses/{businessId}/flows")
    public ApiResponse<Map<String, Object>> addFlow(@PathVariable String businessId,
                                                     @RequestBody Map<String, Object> body) {
        try {
            Flow flow = readFlow(body);
            return ApiResponse.ok(editor.addFlow(businessId, flow).toMap());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40000, e.getMessage());
        }
    }

    /** 删除一个环节。 */
    @DeleteMapping("/businesses/{businessId}/flows/{flowKey}")
    public ApiResponse<Map<String, Object>> removeFlow(@PathVariable String businessId,
                                                       @PathVariable String flowKey) {
        return ApiResponse.ok(editor.removeFlow(businessId, flowKey).toMap());
    }

    // ── 步骤 ────────────────────────────────────────────────────────────────

    /**
     * 在环节里插入一步。body 即步骤 JSON；{@code atIndex}（查询参数）省略或超出时追加末尾。
     */
    @PostMapping("/businesses/{businessId}/flows/{flowKey}/steps")
    public ApiResponse<Map<String, Object>> addStep(@PathVariable String businessId,
                                                    @PathVariable String flowKey,
                                                    @RequestParam(required = false) Integer atIndex,
                                                    @RequestBody Map<String, Object> body) {
        try {
            FlowStep step = readStep(body);
            return ApiResponse.ok(editor.addStep(businessId, flowKey, step, atIndex).toMap());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40000, e.getMessage());
        }
    }

    /** 删除环节里的第 {@code stepIndex} 步。 */
    @DeleteMapping("/businesses/{businessId}/flows/{flowKey}/steps/{stepIndex}")
    public ApiResponse<Map<String, Object>> removeStep(@PathVariable String businessId,
                                                       @PathVariable String flowKey,
                                                       @PathVariable int stepIndex) {
        return ApiResponse.ok(editor.removeStep(businessId, flowKey, stepIndex).toMap());
    }

    /**
     * 一键插入转换步骤（R13）：在 {@code beforeStepIndex} 之前插一步 {@code ai.stt} / {@code ai.tts}。
     *
     * <p>body：{@code {"converter": "ai.stt"}}。只有 text ↔ audio 允许插入转换，其它一律拒绝。</p>
     */
    @PostMapping("/businesses/{businessId}/flows/{flowKey}/convert")
    public ApiResponse<Map<String, Object>> insertConverter(@PathVariable String businessId,
                                                            @PathVariable String flowKey,
                                                            @RequestParam int beforeStepIndex,
                                                            @RequestBody Map<String, Object> body) {
        String converter = body.get("converter") instanceof String s ? s : null;
        return ApiResponse.ok(editor.insertConverter(businessId, flowKey, beforeStepIndex, converter).toMap());
    }

    // ── 界面资源 ────────────────────────────────────────────────────────────

    /** 新增一个界面资源。body 即界面 JSON（{@code {key, owner?, template, fields}}）。 */
    @PostMapping("/businesses/{businessId}/uis")
    public ApiResponse<Map<String, Object>> addUi(@PathVariable String businessId,
                                                   @RequestBody Map<String, Object> body) {
        try {
            UiResource ui = readUi(body);
            return ApiResponse.ok(editor.addUi(businessId, ui).toMap());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40000, e.getMessage());
        }
    }

    /** 删除一个界面资源。 */
    @DeleteMapping("/businesses/{businessId}/uis/{uiKey}")
    public ApiResponse<Map<String, Object>> removeUi(@PathVariable String businessId,
                                                     @PathVariable String uiKey) {
        return ApiResponse.ok(editor.removeUi(businessId, uiKey).toMap());
    }

    /** 把某个界面设为初始界面（挪到 {@code uis[]} 首位）。 */
    @PostMapping("/businesses/{businessId}/uis/{uiKey}/initial")
    public ApiResponse<Map<String, Object>> setInitialUi(@PathVariable String businessId,
                                                         @PathVariable String uiKey) {
        return ApiResponse.ok(editor.setInitialUi(businessId, uiKey).toMap());
    }

    // ── 镜像 ────────────────────────────────────────────────────────────────

    /** 生成镜像配置（R23）：槽位互换。单设备形态返回错误。 */
    @PostMapping("/businesses/{businessId}/mirror")
    public ApiResponse<Map<String, Object>> generateMirror(@PathVariable String businessId) {
        return ApiResponse.ok(editor.generateMirror(businessId).toMap());
    }

    // ── 资源抽屉 ────────────────────────────────────────────────────────────

    /**
     * 资源抽屉（R26）：界面资源与值资源**统一列出，不分抽屉**，每条标出产生位置。
     *
     * <p>两类资源：</p>
     * <ul>
     *   <li><b>界面</b>（{@code uis[]}）：产生位置是 {@code uis[0]} 这类配置路径；</li>
     *   <li><b>值</b>（音频 / 文本这类步骤产出，以及触发器交给环节的值）：产生位置是
     *       {@code flows[1].steps[0].produces.audio} 这类路径（R26 的"引用位置 vs 产生位置"就靠它）。</li>
     * </ul>
     *
     * <p>转换步骤的产出（如 {@code @say.audio}）只进抽屉展示、**不进资源区**（业务模型 §5.5），
     * 这里用 {@code transient: true} 标出——它只在本次交互内可见。</p>
     */
    @GetMapping("/businesses/{businessId}/resources")
    public ApiResponse<Map<String, Object>> resources(@PathVariable String businessId) {
        BusinessDefinition definition = editor.current(businessId);
        if (definition == null) {
            return ApiResponse.error(40400, "business definition not found: " + businessId);
        }

        List<Map<String, Object>> uis = new ArrayList<>();
        for (UiCatalog.UiEntry entry : UiCatalog.compile(definition, sectionTypes).catalog().entries()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("kind", "ui");
            item.put("key", entry.key());
            item.put("owner", entry.owner() == null ? null : entry.owner().id());
            item.put("template", entry.template());
            item.put("initial", entry.initial());
            item.put("origin", "uis");
            item.put("referencedBy", entry.referencedBy());
            uis.add(item);
        }

        List<Map<String, Object>> values = new ArrayList<>();
        ValueTable table = ValueTable.build(definition, actionCatalog);
        for (Flow flow : definition.flows()) {
            for (ValueTable.Entry entry : table.of(flow.key()).values()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("kind", "value");
                item.put("name", "@" + entry.name());
                item.put("type", entry.type() == null ? null : entry.type().id());
                item.put("flowKey", flow.key());
                item.put("origin", entry.origin());
                item.put("fromTrigger", entry.fromTrigger());
                item.put("transient", true);
                values.add(item);
            }
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("businessId", businessId);
        data.put("uis", uis);
        data.put("values", values);
        return ApiResponse.ok(data);
    }

    // ── 内部：从 body 还原模型（复用 Codec 的解析语义）──

    private static Flow readFlow(Map<String, Object> body) {
        // 复用 Codec 的单环节解析：包一个最小定义再取回第一个环节
        Map<String, Object> wrapper = new LinkedHashMap<>();
        wrapper.put("id", "__probe__");
        wrapper.put("name", "__probe__");
        wrapper.put("devices", Map.of("local", Map.of()));
        wrapper.put("flows", List.of(body));
        return BusinessDefinitionCodec.fromMap(wrapper).flows().get(0);
    }

    private static FlowStep readStep(Map<String, Object> body) {
        Map<String, Object> wrapper = new LinkedHashMap<>();
        wrapper.put("id", "__probe__");
        wrapper.put("name", "__probe__");
        wrapper.put("devices", Map.of("local", Map.of()));
        Map<String, Object> flow = new LinkedHashMap<>();
        flow.put("key", "__probe__");
        flow.put("steps", List.of(body));
        wrapper.put("flows", List.of(flow));
        return BusinessDefinitionCodec.fromMap(wrapper).flows().get(0).steps().get(0);
    }

    private static UiResource readUi(Map<String, Object> body) {
        Map<String, Object> wrapper = new LinkedHashMap<>();
        wrapper.put("id", "__probe__");
        wrapper.put("name", "__probe__");
        wrapper.put("devices", Map.of("local", Map.of()));
        wrapper.put("uis", List.of(body));
        return BusinessDefinitionCodec.fromMap(wrapper).uis().get(0);
    }
}
