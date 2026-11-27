package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.orchestration.edit.BusinessEditorResourceQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;


/**
 * 编辑器接口（M10）：给前端编辑器与（将来的）Agent 提供**稳定的编辑面**。
 *
 * <p>前端页面本身不在本仓库（§7.4），这里的交付形态是"能被外部调用的 HTTP 接口"。
 * 它与调试域（{@code DebugController}）的分工：调试域暴露"存储/校验/编译"这些底层事实，
 * 本控制器提供编辑资源查询；定义修改统一通过业务定义 PUT 显式保存，避免局部操作隐式生成版本。</p>
 *
 * <p>编辑器在客户端维护未保存草稿；业务定义 PUT 是唯一保存入口。部署时把当时已保存的定义冻结进独立快照。</p>
 */
@RestController
@RequestMapping("/api/v1/sdui/editor")
@RequiredArgsConstructor
public class EditorController {

    private final BusinessEditorResourceQueryService resources;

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
    public ApiResponse<BusinessEditorResourceQueryService.ResourceDrawer> resources(@PathVariable String businessId) {
        return resources.resources(businessId).map(ApiResponse::ok)
                .orElseGet(() -> ApiResponse.error(40400,
                        "business definition not found: " + businessId));
    }
}
