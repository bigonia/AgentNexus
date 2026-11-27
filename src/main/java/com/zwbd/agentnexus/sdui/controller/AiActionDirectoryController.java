package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.orchestration.catalog.AiActionDirectoryService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** AI-facing action directory: live device capabilities joined with the maintained business guide. */
@RestController
@RequestMapping("/api/v1/sdui/ai/apps")
@RequiredArgsConstructor
public class AiActionDirectoryController {

    private final AiActionDirectoryService directory;

    @GetMapping("/action-catalog")
    public ApiResponse<AiActionDirectoryService.Directory> actionCatalog() {
        return ApiResponse.ok(directory.directory());
    }

    @GetMapping("/context")
    public ApiResponse<RuntimeContext> runtimeContext() {
        return ApiResponse.ok(new RuntimeContext("1",
                "本接口只展示已部署实例；定义草稿和编辑能力不在运行期目录中。",
                "flows 中每个元素是一个环节，由 entry 触发，steps 按顺序执行。",
                "entry.kind=device 表示设备上的交互，AI 不能发起。",
                "entry.kind=external 表示外部调用；AI 使用部署签发的 EXTERNAL 凭据，并按 entry.values 提供值。",
                "target=local 表示本机 device；target=target 表示实例 targets 中的设备集合。",
                "produces 声明步骤输出，后续用 @名称引用；ui 与 bind 表示界面资源及字段绑定。",
                "一次 external 调用从该环节第一步运行到最后一步；不要自行跳步或编造执行结果。",
                "设备能力来自设备上报的 Schema；业务含义与使用时机来自 action-catalog。缺少说明时不要推断。"));
    }

    public record RuntimeContext(String version, String scope, String flowSemantics,
                                 String deviceEntry, String externalEntry, String targetSemantics,
                                 String valueAndUiSemantics, String executionSemantics,
                                 String actionCatalogSemantics) { }
}
