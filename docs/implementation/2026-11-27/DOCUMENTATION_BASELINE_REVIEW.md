# 文档基线核对与更新

核对日期：2026-11-27。结论：更新前的总基线、模块基线与当前实现不完全一致；日期增量未充分合并，部分旧规则已经被替代。

核对对象为当前工作区（包含未提交实现），不是 Git HEAD 或已部署服务。前端只读检查，未修改前后端功能代码。已有工作区改动及历史归档保留。

## 主要偏差与修订

| 主题 | 更新前描述 | 当前实现与基线修订 | 核对依据 |
| --- | --- | --- | --- |
| 文档入口 | 根 README 引用已迁移或删除的文档 | 指向 docs/README、整体和模块基线、终端交互目录 | 实际文件目录 |
| 设备契约 | Command 8 / UI 3 | 平台协商要求 Command 10 / UI 4；仍按设备声明判断功能 | `v2/capability/TerminalSchemaVersions`、`v2/transport/V2SessionBootstrapService` |
| 设备执行 | Agent 场景、控制会话、持续占用和整机忙 | 普通命令按设备跑道执行；录音冲突例外；SD 完整任务队列 | `scene/TerminalSceneService`、`resource/device/SdOperationQueue` |
| 页面恢复 | 旧 Agent 展示、临时保护和回首页语义混杂 | 单层原页面恢复、连续临时页面重新计时、工作流输出不自动归还 | `TerminalSceneService`、`TerminalSceneRegistry` |
| 用户凭据 | 明文仅创建返回，编辑与部署另行授权 | 加密恢复、重复导出，新 Token 默认创作与部署权限 | `security/AgentTokenService`、`AgentTokenCipher`、迁移 V43/V44 |
| 业务编辑 | 交互自动镜像及旧编辑器操作地图 | 单机／双机，独立镜像开关、当前画布及页面管理 | 前端 `components/business/BusinessEditor.vue`、`composables/useBusinessEditor.ts` |
| 部署素材 | 部署前必须手工同步，自动准备待实现 | 安装自动读取清单、同步固定 hash 并等待；45 秒窗口后可重试原部署 | `orchestration/resource/DeploymentMaterialPreparationService`、`deploy/DeploymentService` |
| 素材字段 | 不支持标题、作者绑定 | 支持 title / artist 元数据，和内容消费分别检查 | `orchestration/resource/BusinessMaterialService` |
| 工作流编辑 | 旧修订冲突和执行占用描述 | 同工作流运行 FIFO；编辑等运行结束；review/save 返回 revisionMatches，保存使用编辑时当前修订 | `workflow/WorkflowV2Runtime`、`WorkflowV2AgentService` |
| 部署状态 | 快照与安装成功容易混用 | 生命周期与逐设备 applied 分开，重试原部署 | `deploy/DeploymentManagementService`、前端部署详情 |
| 菜单容量 | 普遍最多五项或统一分页 | 统一应用菜单每页三个入口，旧 Studio 场景菜单仍最多五项 | `WorkflowInteractionRuntime`、`TerminalSceneService` |
| MCP 与作品 | 增量描述分散，旧操作被误当顶层工具 | 四个固定入口、渐进发现、作品跨模型复用 | `agent/AgentMcpGateway`、`resource/creation/StudioCreationService` |
| Lua 创作 | 设计与已实现链路混杂 | 上下文、隔离预览、previewIds 发布门禁、部署状态分别说明 | `preview/`、`controller/LuaPreviewController`、前端 `views/preview/LuaPreviewView.vue` |
| 调试 | 通用目录九项 | 当前十四项，按设备支持过滤；补充资源预览与 Lua 创作预览区别 | `v2/debug/DebugOperationCatalog`、`controller/SduiResourceController` |

上述后端类均位于 `src/main/java/com/zwbd/agentnexus/` 下，SDUI 类省略 `sdui/` 前缀；前端位于 `../sdui-studio-web/src/`。

## 更新范围与验证

更新根 README、docs 导航、项目整体基线和七个核心模块基线。保留日期目录作为当时设计及验证记录，不将其全文改写成当前行为。当前阅读顺序为整体基线 → 对应模块基线 → 专题及历史记录。

静态检查十个当前入口和基线文件的 Markdown 本地链接，未发现缺失目标；复查旧 Schema、Token 默认权限、手工同步前置条件和 Agent 场景占用等关键描述。此次仅改文档，未运行单元测试、编译、数据库迁移、容器验证、服务发布或设备操作。

容器／真实数据库／线上 MCP 与 Lua 实屏验收，以及灯光固件构建和真机联调，仍不能从源码完成推定通过。普通用户平台登录、本地软件／手机 APP、动态 SD 素材菜单等仍不作为现有交付能力。

另发现 `AgentMcpGuide` 内部分指引文本仍提到仅当前进程保留操作记录、旧修订冲突和资源忙处理方式，与新持久化及执行规则存在差异。本次同步的是仓库文档，未修改运行时指引代码；接入时应以实际操作契约、结果和当前基线判断，后续需单独修正这些运行时文案。
