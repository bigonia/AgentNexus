package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.orchestration.ui.UiTemplateCatalog;
import com.zwbd.agentnexus.sdui.orchestration.contract.ActionCatalog;
import com.zwbd.agentnexus.sdui.capability.contract.TriggerSourceCatalog;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 静态目录 API。
 *
 * <p>这里只提供<b>与具体设备无关</b>的部分：Section 类型、触发源族与平台内置动作。
 * 设备相关的能力目录在 {@code /capabilities/{deviceId}}——两边共用同一份定义，不各存一套。</p>
 *
 * <p>管理面边界见 {@code docs/sdui/PLATFORM_REFACTOR.md} §3；端点明细以本控制器和 OpenAPI 为准。</p>
 */
@RestController
@RequestMapping("/api/v1/sdui/catalog")
@RequiredArgsConstructor
public class BusinessCatalogController {

    private final UiTemplateCatalog sectionTypeCatalog;
    private final ActionCatalog actionCatalog;
    private final TriggerSourceCatalog triggerSources;

    /** 全局静态目录。 */
    @GetMapping
    public ApiResponse<CatalogProjection> catalog() {
        return ApiResponse.ok(new CatalogProjection(sectionTypes(), triggerSources.sources(), actionNames()));
    }

    /** Section 类型目录（03_UI_MODEL.md §2.1 的五类及其字段）。 */
    @GetMapping("/sections")
    public ApiResponse<Map<String, UiTemplateCatalog.Template>> sections(
            @org.springframework.web.bind.annotation.RequestParam(required = false) String deviceId) {
        return ApiResponse.ok(deviceId == null ? sectionTypes() : sectionTypeCatalog.forDevice(deviceId));
    }

    /** 触发源族。设备实际声明哪些触发源由能力 Schema 决定。 */
    @GetMapping("/triggers")
    public ApiResponse<List<TriggerSourceCatalog.Source>> triggers() {
        return ApiResponse.ok(triggerSources.sources());
    }

    /** 平台可下发的动作名清单（并集，去重）。具体设备能否使用由能力 Schema 的 usableIn 决定。 */
    @GetMapping("/actions")
    public ApiResponse<List<String>> actions() {
        return ApiResponse.ok(actionNames());
    }

    private Map<String, UiTemplateCatalog.Template> sectionTypes() {
        return sectionTypeCatalog.all();
    }

    private List<String> actionNames() {
        return List.copyOf(actionCatalog.platformActionNames());
    }

    public record CatalogProjection(Map<String, UiTemplateCatalog.Template> sections,
                                    List<TriggerSourceCatalog.Source> triggers,
                                    List<String> actions) { }
}
