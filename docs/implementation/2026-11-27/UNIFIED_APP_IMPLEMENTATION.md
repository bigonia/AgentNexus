# 统一业务内核实施记录

日期：2026-11-27。状态对象：创作基础、统一安装、FIFO 串行运行、处理器等待续接、运行取消、实例状态与产物持久化（元数据+字节+引用保留）已实现，终端规则下沉、外部凭据、管理前端及旧体系切换尚未完成；均未提交、部署或真实平台验收。

实施依据：用户要求“开始执行工作流相关代码调整”。本轮先交付可独立检查的定义、校验、保存和发现链路，不将尚未确定的终端安装协议写成可用能力，不修改 Lua 模块定义、版本或部署生命周期。整体范围见[裁剪记录](PLATFORM_FEATURE_REDUCTION.md)，目标方案见[内核设计](AGENT_BUSINESS_KERNEL_DESIGN.md)。

## 本轮代码

- 新增 `sdui/app/definition` 与 `sdui/app/api`，使用 schemaVersion=1 的统一业务定义，不接受旧 Studio／V2 JSON。逻辑设备角色不保存真实设备 ID。
- 定义包含命名页面、具名操作、button/menu/external/open 入口及显式实例状态契约。菜单每个选项绑定明确入口，拒绝重复触发和占用原生导航按键。
- 步骤包含 call、if、process、state.set；统一使用 ref/literal。操作调用使用 `operation.<名称>`，输入输出显式隔离，禁止递归、分支输出越界和未保证存在的字段引用。
- `page.open` 使用固定 pageId 与可选字段覆盖；原生页面限文本、指标卡、菜单。Lua 类型继续写 `custom.*`，不新增 moduleId/revision 语法，真实设备字段与模块可用性仍在后续安装检查。
- 原子动作参数复用当前动作目录；这只是能力适配复用，不将新定义转换为旧工作流运行。依赖记录区分页面、Lua Section、素材、作品和固定处理器修订。
- 生成每个入口的连续本机前缀候选。动态数据、条件、状态、处理器、跨设备及暂不支持下沉的能力形成边界，后续动作不提前下沉。操作调用当前保守留平台，尚未展开为本地动作。
- 所有分析返回 `phase=draft`，明确未检查真实设备绑定、能力、Lua 可用性和资源副本；没有可下发的安装规则。
- 保存按用户隔离并严格比较 expectedRevision；新建可由平台分配 appId，每次保存保留独立不可变历史修订。读取支持分页和指定历史修订。

## Agent 接入

沿用 MCP 四入口，不新增 MCP 服务器。`nexus_guide(topic=apps)` 说明阶段，`nexus_discover(group=apps,level=custom)` 按需发现：

| 操作 | 行为 |
| --- | --- |
| app_contract | 按 overview/schema/actions/action/example 读取必要契约 |
| app_review | 校验完整定义并返回引用问题、依赖和候选执行位置，不保存 |
| app_save | expectedRevision=0 新建；更新传 appId 与当前 revision；不安装 |
| app_list | 每页20项，按 nextOffset 翻页 |
| app_get | 获取当前或指定历史修订 |
| app_install | 冻结修订、按角色绑定设备，校验归属与页面模板能力，逐设备记录 ready/failed；requestId 幂等 |
| app_status | 查询安装的冻结修订、角色绑定、启用状态、实例状态与逐设备结果 |
| app_control | enable/disable/uninstall；open 需前台切换，尚未接通 |
| app_invoke | 在安装的 FIFO 串行跑道上排队调用具名操作，传入结构化 input，返回 runId 与 queued 状态 |
| app_run | 按 runId 查询运行的 status/result/error；等待处理器时返回 taskId 与 result_ready |
| app_cancel | 取消仍排队中的运行；执行中或终态不能取消 |
| app_resume | 在处理器结果就绪（result_ready）后从检查点继续原运行 |

发现与调用都要求当前创作授权，执行授权不隐含创作授权；仍区分 nexus_read 与 nexus_execute。`app_install/app_control/app_invoke` 属执行授权（变更），`app_status/app_run` 属创作授权（只读）。安装响应明确 `terminalRulesInstalled=false`，不把新 appId 传给旧 workflow_* 或 studio_*。

完整示例：`src/main/resources/app/app-example.json`；结构契约：同目录 `app-definition.schema.json`。语义校验还检查引用、菜单映射、类型、依赖及调用图，不能只通过 JSON Schema 宣告定义有效。

## 数据与限制

新增 Flyway V50：`sdui_app`、`sdui_app_revision`；V51：`sdui_app_installation`、`sdui_app_install_device`（冻结修订、角色绑定与逐设备就绪状态）；V52：`sdui_app_installation.state`（实例状态）与 `sdui_app_run`（运行记录）；V53：`sdui_app_artifact`、`sdui_app_artifact_reference`（产物元数据与引用保留）；V54：`sdui_app_checkpoint`（处理器等待检查点）。不修改或迁移现有业务及安装。当前工作区另有 V49 Lua 验证字段迁移，不属于本轮新增。未对实际数据库执行迁移。

处理器任务复用现有 `sdui_workflow_task` 执行端机制（claim/complete），`sdui_app_checkpoint` 独立于工作流 V2 检查点；`processing_claim` 的领取查询同时覆盖两张检查点表，故 **V54 必须先于处理任务领取生效**（随本轮迁移一并应用）。

定义最多256 KiB、8个角色、16个页面、32个操作、64个入口、全定义64步、条件4层、操作调用8层，展开步骤不超过64。菜单暂沿用最多5项的现有字段限制，不代表未来终端缓存页面容量已经确定。

输入和状态 Schema 支持有限 JSON 类型与约束；音频使用类型化产物引用。运行时解释器已支持 ref/literal 求值、state.set 写回安装实例状态、if 条件、operation.<名称> 调用、page.open 与设备动作（复用 WorkflowV2Actions）。产物侧已落地**元数据、字节上传与引用保留**（`AppArtifactService` + `AppArtifactFiles`：上传/读取/归属校验/引用保留/过期回收，按内容 sha256 去重落盘，默认保留 7 天）。**尚未接入**外部调用文件授权（外部凭据）。

## 验证与剩余项

执行最小专项检查：`./mvnw -q -Dtest=AppDefinitionCompilerTest,AppDefinitionStoreTest,AppInstallationServiceTest,AppRuntimeServiceTest,AppRunQueueTest,AppArtifactServiceTest,AgentMcpGatewayTest test`，56项通过。覆盖菜单与页面、跨设备顺序、类型与分支引用、递归、修订冲突、安装的角色绑定/归属/页面模板能力校验、requestId 幂等、enable/disable/uninstall、ref/literal 求值与 state.set 写回、if 分支、设备动作按角色路由、FIFO 串行与排队上限、排队运行取消、处理器任务建立与检查点续接、产物注册去重/字节上传读取/归属/引用保留、run 查询及 MCP 权限边界。该检查不连接真实数据库或终端，不代表安装和设备效果验收。

统一安装只做「冻结修订 + 角色绑定 + 归属与页面模板能力校验 + 逐设备状态」，**尚未向终端下发规则**（terminalRulesInstalled=false），也未做逐动作能力校验或资源副本准备。运行解释器按安装 **FIFO 串行**执行（`AppRunQueue`：同安装顺序、不同安装并行、每安装排队上限 64），状态机含 queued/running/succeeded/failed/waiting_processor/result_ready/cancelled。`process` 步骤在同事务内建立处理器任务与 `sdui_app_checkpoint`，运行进入 waiting_processor；处理器完成（worker complete）后 `app_run` 报 result_ready，`app_resume` 从检查点把输出写入 `steps.<stepId>` 并继续剩余顶层步骤。处理器步骤暂仅支持放在操作顶层。

后续仍需完成：外部调用文件授权与凭据、逐动作真实能力与资源准备、终端本地规则编译、管理前端只读与运维入口。接通新生命周期后删除 Studio/V2 创作和运行入口；现有共享能力服务不能按旧编排目录直接删除。

本轮没有修改前端或终端代码，没有替换当前部署。旧体系仍是现行运行入口，属于实施期间尚未切换的状态，不是长期兼容方案。开发者应继续本记录，不把创作基础完成标记为整体裁剪完成。

## 2026-12-01 后续实施

终端安装、原生页面／菜单投影、固定页面连续前缀与平台余链续接、open 入口、冻结恢复和统一业务管理前端已补充源码。新增 V55，尚未实际迁移或真机验收。此前 terminalRulesInstalled 恒为 false 的实现已替换为逐设备确认结果；整体旧体系切换仍未完成。具体行为、限制与剩余项见[终端安装与入口续接第一批实施](../2026-12-01/UNIFIED_WORKFLOW_TERMINAL.md)。

## 2026-12-01 主链路切换

统一外部凭据、事务幂等回执、文件范围和录音产物衔接、依赖预检、设备首页及重连恢复已接通；MCP 与旧创作/执行 HTTP 入口已切换。当前行为以[主链路切换记录](../2026-12-01/UNIFIED_WORKFLOW_CUTOVER.md)为准。旧类尚未全部物理删除，未发布、迁移现有数据库或完成真机联调。
