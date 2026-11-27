# Agent 自动化业务 V2 接入

日期：2026-10-30。

状态：验证版代码已实现，后端编译、前端类型检查与构建通过。数据库迁移、服务启动、MCP 客户端接入及真实终端效果尚未验证。本文描述已编写的入口和行为，不将构建结果视为真机验收。

## 1. 接入准备

V2 独立于原业务编辑模块，通过统一 Agent MCP 开放，复用现有业务创作和执行权限。

| 能力组 | MCP | HTTP |
| --- | --- | --- |
| 创作 | `/api/v1/sdui/mcp/agent` | `GET /api/v1/sdui/agent-authoring/tools`，`POST /api/v1/sdui/agent-authoring/{工具名}` |
| 执行 | `/api/v1/sdui/mcp/agent` | `GET /api/v1/sdui/agent-deployment/tools`，`POST /api/v1/sdui/agent-deployment/{工具名}` |

使用后端接入配置下发的完整地址。请求携带 `Authorization: Bearer <用户Token>`。创作需要业务编辑授权，运行、启用、停用和运行查询需要部署执行授权；管理员 JWT 不作为 MCP 凭据。

管理员在“用户与 Agent 接入”选择用户，配置业务编辑与部署执行权限，必要时重置 Token 后重新导出接入包。重置会使旧配置失效，不必为接入 V2 无故重置已有同时具备两项权限的 Token。新导出的接入包已补充 V2 工具说明。

部署代码后启动服务，由 Flyway 应用 V30、V31，新增独立定义、不可变修订和运行记录表。本次实现未自动执行迁移或重启已有服务。V2 使用现有在线终端连接，尚未实现 PC 软件、APP 或蓝牙链路。

## 2. 最短使用流程

在同一个 MCP 中，按工具返回的契约完成自动化生命周期：

Agent 应完成：

1. 从设备服务的 `list_devices` 取得当前用户实际设备 ID。
2. 调用 `workflow_get_contract`，按需传入 `deviceId`、`action` 或 `example`。
3. 构造完整 JSON，选择稳定且唯一的 `workflowId`，使用 `expectedRevision=0` 调用 `workflow_review`。
4. 修复返回的问题，通过 `workflow_save` 保存，取得修订号。
5. 调用 `workflow_run`，指定该修订、稳定 `requestId` 和 `input`。
6. 使用返回的 `runId` 调用 `workflow_get_run`，直到 `finished=true`。

保存、校验不操作终端，run 和 enable 会产生真实设备动作。

## 3. 工具

### 创作服务

| 工具 | 主要参数与结果 |
| --- | --- |
| `workflow_get_contract` | 可选 `action`、`deviceId`、`example`；返回定义 Schema、动作输入输出、规则、模板及完整示例 |
| `workflow_list` | 当前用户最近更新的最多100份定义、修订和状态 |
| `workflow_get` | `workflowId`；返回完整定义、修订及状态 |
| `workflow_review` | `workflowId`、`expectedRevision`、`definition`；返回问题、修改差异和修订匹配情况，不保存 |
| `workflow_save` | 同 review；校验并按修订保存，新建为0，修改使用已读取修订；启用或运行中拒绝修改 |
| `workflow_delete` | `workflowId`；删除未启用且未运行的定义与修订，运行记录保留，可按已有 runId 查询 |

`example` 支持 `external`（默认双屏展示）、`device_event`（按键联动）、`capture`（录音转写展示）、`menu`（菜单音乐播放器）。示例中的设备 ID 及事件占位符必须替换为真实契约值。

### 部署执行服务

| 工具 | 主要参数与结果 |
| --- | --- |
| `workflow_run` | `workflowId`、`expectedRevision`、`requestId`、`input`；只调用 external 入口，返回可查询的运行记录 |
| `workflow_enable` | `workflowId`、`expectedRevision`；启用 device_event 或 menu_select 入口，准备规则并显示指定触发页面 |
| `workflow_disable` | `workflowId`；阻止新事件并请求取消后续步骤，分别报告终端规则清理是否确认 |
| `workflow_status` | `workflowId`；返回当前修订、启用修订、busy、triggerPageActive、最近事件与下一步提示 |
| `workflow_list_events` | `workflowId`；最近50次按键事件受理回执、拒绝／忽略原因及 runId |
| `workflow_get_run` | `runId`；查询逐步骤状态、动作确认点、结果和失败原因 |
| `workflow_list_runs` | `workflowId`；查询最近50次运行 |
| `workflow_cancel` | `runId`；请求取消后续步骤，不能当作已下发动作已停止 |

重复 run 时保留相同 `requestId`、修订和输入，返回同一运行；相同标识用于不同输入会拒绝。运行记录持久化，服务重启后正在执行且没有持久等待点的记录标为 `unknown`，不自动重放；process 形成的 waiting/ready 等待点保留并按原位置续接。

## 4. 定义与执行规则

唯一创作源为完整 JSON。字段为 `name`、可选 `description`、`devices`、可选 `inputSchema`、`trigger`、`actions` 和按需 `views`。完整结构由工具返回，JSON Schema 文件仅负责结构，业务校验还检查引用、设备归属和能力。

- 设备角色、页面名称、输入属性和步骤 ID 使用字母开头的字母数字下划线，最长64字符。最多8个角色、4个命名页面；每个设备事件业务只有一个来源页面。
- 一个触发入口，动作顺序执行；支持 `call` 和 `if`，条件分支选择 then 或 else 后继续外层序列。最多64步和4层条件；无循环、并行、定时调度或任意代码。
- 输入 Schema 支持 object、array、string、boolean、integer、number，以及 properties、required、additionalProperties、items、enum、minimum/maximum、minLength/maxLength、minItems/maxItems、description。数组需声明 items。
- 引用使用 `{"ref":"input.message"}` 或 `{"ref":"steps.transcribe.text"}`，只允许必填输入和当前路径已产生的声明输出。条件分支中的输出不在分支外引用。事件可引用 `event.deviceId`、`event.name`；菜单选择另提供字符串 `event.value`。
- `{"literal":值}` 用于字面量数据，尤其是带 ref/literal 保留字段的对象。普通调用输入不进行引用求值。
- 条件比较符为 eq、ne、gt、gte、lt、lte；大小比较只接受数字，条件不是自由文本或脚本。
- 同一业务串行运行，V2 运行期间占用其绑定设备，其他 V2 业务遇到同设备时拒绝执行。已有业务、调试和其他 Agent 占用仍由现有设备执行保护检查。
- 节点失败或离线停止后续步骤，不做整体回滚。取消和授权失效在检查点阻止后续动作，已发送动作按实际回执报告。
- 定义与修订属于用户，Token 重置保留定义；持久部署归属用户，Token 撤销不卸载应用；用户停用后运行受阻，设备解绑删除部署。重启或重连后自动恢复默认启用入口，不重放历史动作。

校验结果区分结构问题、设备能力检查和资源就绪检查。`deviceCompatibilityChecked=false` 表示有绑定设备缺少能力信息或参数需运行时判断；`resourceReadinessChecked=false` 表示没有提前验证素材副本，执行时仍需准备。不能把 review 成功当作物理效果验收。

## 5. 当前动作

| 动作 | 参数 | 输出 / 确认点 |
| --- | --- | --- |
| `display.text` | text、可选 title | 终端确认 |
| `display.return_list` | 无参数，仅限同设备 menu_select 工作流 | 返回触发菜单，允许本地音乐继续播放 |
| `audio.replace_material` | resourceId | 停止本调用方原音频并确认后准备、播放新素材；未知结果不重试 |
| `audio.stop` | 无参数 | 停止本调用方素材播放，空闲时成功；不停止网络音频/其他会话 |
| `display.section` | sectionType、fields | 非菜单 Section，终端确认 |
| `light.set` | r/g/b：0–255，brightness：0–100，可选 mode | 终端确认；模式从能力契约选择 |
| `light.off` | 空对象 | 终端确认 |
| `audio.speak` | text：1–500字符 | TTS 与音频传输确认，不等于播报结束 |
| `audio.tone` | tone：short/double/low | 音频传输确认，不等于播放结束 |
| `audio.record` | durationMs：100–30000 | 定时停止并收到音频，产出 audio |
| `audio.transcribe` | audio：上游录音引用，无 device | 产出 text；需要已配置 STT 提供方 |
| `device.volume` | value：0–100 | 终端确认 |
| `device.brightness` | value：0–100 | 终端确认 |
| `image.material` | resourceId | 自动准备并显示图片素材，终端确认 |
| `audio.material` | resourceId | 自动准备并播放音频素材，开始播放不等于结束 |

V2 素材动作与基础入口共用自动准备逻辑，无需 Agent 手工同步。校验不检查设备副本，执行时核对清单、按需传输并确认就绪。

除 audio.transcribe 外均指定设备角色。录音音频只在当前运行内引用，运行结果展示其类型标记，不将原始载荷写入响应。图示、Canvas 动作、直接文件展示及其他能力暂未接入 V2；普通 Agent 设备能力入口继续可用。


协议交互和结果语义见 [Agent MCP 当前能力与交互边界](../../agent/2026-10-30/MCP_CAPABILITIES.md)。

菜单入口的定义、限制与示例见[菜单播放器升级](../../agent/2026-10-30/MENU_PLAYER.md)。


### 持久应用部署（2026-10-31）

Flyway V32 新增工作流应用安装记录，保存冻结定义与修订、设备绑定、启用意图、默认入口、展示顺序、设置修订和创建来源，不保存登录凭据或终端事件令牌。旧进程中的临时启用状态无法从历史事件可靠推断，升级后需对需要保留的应用调用一次 workflow_enable；之后支持自动恢复。

部署执行服务新增 workflow_apps_list、workflow_apps_show、workflow_app_configure、workflow_open、workflow_uninstall，沿用现有部署执行授权。配置更新的 expectedRevision 使用 deployment.revision；工作流定义修改仍使用工作流 revision。安装后需先卸载才能删除定义，停用后可修改定义，再 enable 更新安装快照。

默认应用切换不会立即抢占前台；显式 open 需要设备空闲。终端应用列表已于2026-11-20接入统一分页入口，每页3项并支持前后翻页，不再以5项限制总数。恢复使用当前连接就绪状态，重新生成事件令牌，不恢复过去运行或音频播放。


## 应用具名操作与输入入口（2026-10-31）

已加入 operations、exports、invoke 和当前 device_event 页面附加 buttonBindings，菜单、按钮和外部调用可复用具名操作。Agent 新增 workflow_get_operations、workflow_invoke、device_get_inputs，以及受限 HTTP 凭据签发、查询和撤销。外部操作只使用安装冻结修订，运行记录带来源和操作名，HTTP 凭据仅授权指定操作。V33 新增外部凭据摘要及作用域记录。

device_simulate_input 已开放校验入口，但终端未实现输入注入与关联回执，明确返回 terminal_support_required，不执行替代动作。固件未修改；所需终端配合及完整接入说明见应用输入与外部交互文档 APPLICATION_INTERACTIONS.md。


## 自定义处理任务（2026-11-01）

工作流新增 process 步骤，指定 processor、processorRevision、with 和 timeoutSeconds。处理器通过 MCP 声明输入输出契约，执行端主动领取和提交结果，不要求外部服务器。V34新增处理器、执行端、任务与检查点；V35保存处理器修订快照。

运行进入 waiting_processor 后保存冻结定义、剩余分支及操作作用域，释放运行线程和设备执行保留。结果校验通过后续接，前序设备动作不重放；结果需要等待设备、资源或前台时返回 result_ready，可用 workflow_resume 显式继续。processing_get_task 查询任务，processor_get_contract 查询契约。

等待点不持久保存运行内音频，语音场景先STT再交出文字。内置能力与用户程序通过JSON阶段结果衔接；平台不托管用户代码、API Key或通用对话记忆。详细开发方式见 Agent 模块的 PROCESSING_TASKS.md。
