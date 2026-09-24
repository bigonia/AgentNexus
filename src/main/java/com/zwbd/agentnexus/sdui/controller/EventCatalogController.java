package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.section.SectionTypeCatalog;
import com.zwbd.agentnexus.sdui.orchestration.contract.ActionCatalogService;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfig;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigValidator;
import com.zwbd.agentnexus.sdui.v2.business.BusinessScene;
import com.zwbd.agentnexus.sdui.v2.business.ResponseStep;
import com.zwbd.agentnexus.sdui.v2.business.TriggerBinding;
import com.zwbd.agentnexus.sdui.v2.business.TriggerSource;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 静态目录与校验 API。
 *
 * <p>这里只提供<b>与具体设备无关</b>的部分：Section 类型、触发源族与平台内置动作。
 * 设备相关的能力目录在 {@code /capabilities/{deviceId}}——两边共用同一份定义，不各存一套。</p>
 *
 * <p>{@code /validate} 是部署前校验的独立入口，与部署接口走<b>同一个校验器</b>。不复制规则：
 * 两处真值必然漂移。</p>
 *
 * <p>管理面边界见 {@code docs/sdui/PLATFORM_REFACTOR.md} §3；端点明细以本控制器和 OpenAPI 为准。</p>
 */
@RestController
@RequestMapping("/api/v1/sdui/events")
@RequiredArgsConstructor
public class EventCatalogController {

    private final SectionTypeCatalog sectionTypeCatalog;
    private final ActionCatalogService actionCatalog;
    private final BusinessConfigValidator validator;
    private final CapabilityQueryService capabilities;

    /** 全局静态目录。 */
    @GetMapping("/catalog")
    public ApiResponse<Map<String, Object>> catalog() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sections", sections());
        result.put("triggers", triggers());
        result.put("actions", actions());
        return ApiResponse.ok(result);
    }

    /** Section 类型目录（03_UI_MODEL.md §2.1 的五类及其字段）。 */
    @GetMapping("/sections")
    public ApiResponse<Object> sections() {
        return ApiResponse.ok(sectionTypeCatalog.all());
    }

    /** 触发源族。设备实际声明哪些触发源由能力 Schema 决定。 */
    @GetMapping("/triggers")
    public ApiResponse<List<Map<String, Object>>> triggers() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (TriggerSource source : TriggerSource.values()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("source", source.wire());
            entry.put("idPrefix", source.idPrefix());
            result.add(entry);
        }
        return ApiResponse.ok(result);
    }

    /** 平台可下发的动作名清单（并集，去重）。具体设备能否使用由能力 Schema 的 usableIn 决定。 */
    @GetMapping("/actions")
    public ApiResponse<List<String>> actions() {
        return ApiResponse.ok(new ArrayList<>(actionCatalog.platformActionNames()));
    }

    /**
     * 校验一段业务配置能否被指定设备接受。
     *
     * <p>入参（规则组形态，与 {@code business.scenes.replace} 同构）：
     * {@code {deviceId, scenes: [{id, bindings: [{trigger, responses: [{name, body}]}]}]}}。</p>
     *
     * <p>与部署接口共用 {@link BusinessConfigValidator}，所以这里的通过结论对部署成立。</p>
     */
    @PostMapping("/validate")
    public ApiResponse<Map<String, Object>> validate(@RequestBody Map<String, Object> body) {
        String deviceId = string(body.get("deviceId"));
        if (deviceId.isBlank()) {
            return ApiResponse.error(40000, "deviceId is required");
        }

        if (!(body.get("scenes") instanceof List<?> rawScenes)) {
            return ApiResponse.error(40000, "scenes is required");
        }
        BusinessConfig draft = new BusinessConfig(deviceId, 0L, scenesOf(rawScenes));

        BusinessConfigValidator.ValidationResult result =
                validator.validate(capabilities.schemaOf(deviceId).orElse(null), draft);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("deviceId", deviceId);
        response.put("ok", result.ok());
        response.put("errors", result.errors());
        response.put("schemaSynced", capabilities.schemaOf(deviceId).isPresent());
        return ApiResponse.ok(response);
    }

    // ── 内部 ──

    private List<BusinessScene> scenesOf(List<?> rawScenes) {
        List<BusinessScene> scenes = new ArrayList<>();
        for (Object item : rawScenes) {
            if (item instanceof Map<?, ?> map) {
                scenes.add(new BusinessScene(string(map.get("id")), bindingsOf(map.get("bindings"))));
            }
        }
        return scenes;
    }

    private List<TriggerBinding> bindingsOf(Object raw) {
        List<TriggerBinding> bindings = new ArrayList<>();
        if (raw instanceof List<?> items) {
            for (Object item : items) {
                if (item instanceof Map<?, ?> map) {
                    bindings.add(toBinding(map));
                }
            }
        }
        return bindings;
    }

    /**
     * 解析一条绑定。
     *
     * <p>接受两种 trigger 写法：内部逻辑形态 {@code triggerId} + {@code token}，以及终端 wire 形态
     * 的合并名 {@code trigger}（{@code platform.trigger.<token>}）。调试入口按 wire 形态贴请求更自然
     * ——从终端日志里抄一条绑定过来就能直接问平台"这条收不收"。</p>
     */
    private TriggerBinding toBinding(Map<?, ?> raw) {
        String trigger = raw.get("trigger") == null ? null : string(raw.get("trigger"));
        String token = raw.get("token") == null ? null : string(raw.get("token"));
        String triggerId;
        if (trigger != null && !trigger.isBlank()) {
            TriggerSource inferred = TriggerSource.infer(trigger);
            if (inferred == TriggerSource.PLATFORM) {
                triggerId = TriggerSource.PLATFORM.idPrefix();
                if (token == null || token.isBlank()) {
                    token = TriggerSource.tokenOf(trigger);
                }
            } else {
                triggerId = trigger;
            }
        } else {
            triggerId = string(raw.get("triggerId"));
        }

        List<ResponseStep> responses = new ArrayList<>();
        if (raw.get("responses") instanceof List<?> steps) {
            for (Object step : steps) {
                if (step instanceof Map<?, ?> stepMap) {
                    // 同时接受 wire 形态（name/body）与内部形态（action/params）
                    String action = stepMap.get("name") != null
                            ? string(stepMap.get("name")) : string(stepMap.get("action"));
                    Object rawParams = stepMap.get("body") != null ? stepMap.get("body") : stepMap.get("params");
                    Map<String, Object> params = rawParams instanceof Map<?, ?> p ? normalize(p) : Map.of();
                    responses.add(new ResponseStep(action, params));
                }
            }
        }
        return new TriggerBinding(triggerId, TriggerSource.infer(triggerId), token, responses);
    }

    private Map<String, Object> normalize(Map<?, ?> raw) {
        Map<String, Object> result = new LinkedHashMap<>();
        raw.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }

    private String string(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
