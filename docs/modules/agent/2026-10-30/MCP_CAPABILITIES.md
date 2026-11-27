# Agent MCP 当前能力与交互边界

> 2026-11-10 接入方式已升级。当前 MCP 使用 nexus_guide/nexus_discover/nexus_read/nexus_execute 四个入口；本文名称作为 operation 调用。完整当前说明与新覆盖范围见 [MCP 接入评估与改造](../2026-11-10/MCP_ACCESS_REVIEW.md)。

日期：2026-10-30。本文说明代码中的实际入口与语义，不构成真实终端效果验收。

## 1. 一个入口，按权限发现

对外工具统一使用 workflow_* 命名，不携带内部版本代号、验证阶段或模块演进说明。自动化定义不要求 formatVersion；修订号用于并发保存，属于实际操作契约。

MCP 统一使用 `/api/v1/sdui/mcp/agent`，携带用户 Token。接入包只导出一个服务，不再开放独立的 authoring、deployment MCP。旧业务管理仍保留显式授权的 HTTP 入口，不进入默认 MCP 工具列表。

基础入口23个工具，业务创作授权增加6个 V2 工具，执行授权增加8个 V2 工具，同时授权时共37个，无同名工具。发现工具和执行工具都检查权限，不能通过猜测工具名绕过授权。Token 重置后旧凭据失效，资源仍属于用户。

初始化指引与 `get_product_info` 说明普通使用、自动化生命周期、权限与边界。操作返回下一步工具提示，结构化结果与文本结果一致。客户端无需项目源码才能读取设备、动作和定义契约。

## 2. 普通设备使用

- `get_product_info`、`get_current_user`、`list_devices` 了解产品与设备；无设备时凭用户提供的绑定码 `claim_device`。`get_device` 返回最后已知状态，离线历史不视为实时状态。
- `show_content` 展示文字、模板 UI、图片或 Canvas，后续调用更新整屏；按需读取 `get_display_options`。`clear_display` 清除本调用方展示并恢复主页面。
- `notify` 一次组合屏幕、声音与灯光，声音来源互斥，逐通道报告结果。`speak` 单独播报；选项通过 `get_notification_options` 查询。
- `list_materials` 查已有素材。小文件可用 `upload_file(filename,contentBase64)` 导入，最多256 KiB、30分钟有效；只接受已有标准 base64。大文件经 HTTP multipart `/api/v1/sdui/agent/files` 上传，最多16 MiB。`add_material` 保存复用，`delete_material` 删除平台素材而非设备 SD 文件。
- 素材引用内部执行清单核对、按需同步与就绪检查，普通消费不要求 Agent 手工协调；`prepare_material` 用于提前准备。

耗时操作要求唯一 `requestId`。相同工具、标识和参数找回原操作；响应丢失时保留原参数重新调用，不重复播放或通知。使用 `get_operation(operationId)` 查询到 finished=true；响应丢失时可改用 `get_operation(requestId)` 找回记录，不要求设备仍在线。两种查询标识只传一个，记录仅在当前进程保留24小时。`cancel_operation` 阻止尚未执行部分，不撤回已下发动作，不取消共享素材同步。

本地素材音频返回 playbackId，可用 `get_playback` 查询，`stop_playback` 根据终端停止确认报告结果。当前连接仍持有该播放时，get_playback 会向终端刷新状态，statusConfirmed/terminalState/statusError 表达查询确认情况。音频接收、开始播放与播放结束分别判断；TTS／临时音频并未统一提供播放结束查询或停止句柄。

## 3. 自动化创作与运行

自动化采用独立 V2 完整 JSON，普通展示无需创建工作流。

| 意图 | 工具与结果 |
| --- | --- |
| 了解定义方式 | `workflow_get_contract` 返回 Schema、动作输入输出、生命周期与完整示例，可按设备查询真实模板与按键 |
| 查看已有自动化 | `workflow_list`、`workflow_get` 返回定义、修订及状态 |
| 新建或修改 | `workflow_review` 返回字段／步骤问题和差异，`workflow_save` 按修订保存；保存不操作设备 |
| 外部调用 | `workflow_run` 传入修订、稳定 requestId 和 input；同请求返回同一运行 |
| 启用按键 | `workflow_enable` 准备指定页面与规则；`workflow_status` 区分 enabled 与 triggerPageActive |
| 查看按键结果 | `workflow_list_events` 返回最近50次受理回执；accepted 带 runId，rejected／ignored 带原因，received 表示等待处理 |
| 查看执行结果 | `workflow_get_run`、`workflow_list_runs` 返回持久化的步骤状态、详细回执、实际确认点与已执行部分 |
| 结束或删除 | `workflow_cancel` 请求取消后续步骤；`workflow_disable` 停止新触发并分别报告终端清理确认；`workflow_delete` 只删除未启用且未运行的定义 |

V2 支持最多8个设备角色、64步、4层条件；一个外部入口、指定页面 button 入口或菜单选择入口，动作顺序执行，支持 if 与显式输入／上游输出引用。字符串不执行隐式插值，引用使用完整 ref 对象；静态素材引用检查存在性和类型，动态引用运行时检查。正常无人声的转写产出空字符串，可用 if 判断。菜单页通过 menu_select 入口定义，选项使用 label/value，平台签发不可猜测的交互标识，选择结果作为 event.value 进入工作流。菜单保留期间可反复选歌，audio.replace_material 确认停止本调用方旧播放后准备并播放新曲；audio.stop 仅停止本调用方本地素材音频；display.return_list 在播放中返回该工作流的触发菜单。动作涵盖文字、非菜单 Section、灯光、播报、提示音、定时录音、转写、音量、亮度及已有图片／音频素材。素材消费与普通入口共用自动准备逻辑，准备等待期间继续检查取消、授权、归属及运行期限。

运行按绑定设备互斥，失败停止后续步骤，不跨设备回滚。识别到绑定事件后，忙碌、设备冲突、事件队列满或处理前页面已切走的情况由回执分别说明；非触发页面没有上报时，以 triggerPageActive 判断入口状态；status 同时返回最近事件。只有识别到当前启用绑定的上报才归入该工作流，停用后的旧令牌不继续执行。

定义、运行、事件回执和应用部署均持久化。设备断线只清理运行会话，服务重启或重连后等待设备就绪，自动恢复默认启用应用（默认入口未设置或已停用时按列表顺序选择启用入口）；不重放错过事件与未知动作。已部署应用归属用户，MCP Token 撤销不卸载应用，设备解绑删除部署。重启后正在执行但未形成持久等待点的运行及尚未处理完的事件标为 unknown；自定义处理的 waiting/ready 等待点保留并按原位置续接。V31 增加独立事件回执表。

## 4. 结果语义

结果外层 ok 表示当前操作或运行观察是否成功，不将失败运行包裹成成功。queued／running 仍需查询 finished；逐步骤 `expectedConfirmation` 表示预期确认点，只有动作成功后才写入实际 `confirmation`。错误保留原始 error 与 detail，而非仅保留概括文案。

超时、播放开始未确认、停止未确认等归为 unknown，不能推断终端没有执行；应先查询已有结果并核对设备状态，保持原 requestId，不创建新标识盲目重放。部分通知可同时包含已成功和未确认通道，需读取逐通道结果。

取消是检查点行为，180秒运行期限也在检查点判断，不承诺立即打断阻塞动作或停止已发送音频。终端回执不等于物理屏幕回读，也不代表用户已经看见或听见。

## 5. 交互边界

当前支持 Agent 操作设备，以及终端按键或菜单选择触发预定义自动化。菜单交互通过 workflow_get_contract(example=menu) 获取示例，review/save 后 enable；普通 show_content 不创建选择处理器。没有通用按键收件箱、任意 Agent 问答、外部 Agent 唤醒或终端事件订阅。

V2 尚无循环、并行、定时调度、长期共享状态、任意代码或通用网络请求。多终端业务是单次跨设备动作序列，不是多端持续会话应用。后端必须在线；本地软件、蓝牙与轻量云转发仍属后续方向。


### 持久应用入口管理（2026-10-31）

`workflow_enable` 保存冻结修订的安装意图；首个应用自动成为默认启动应用。多个应用可安装，同一设备只激活一个交互入口。`workflow_disable` 保留安装记录并停止新触发，正常停止本应用播放；`workflow_uninstall` 删除安装记录，定义和历史保留。

Agent 使用 `workflow_apps_list` 查询应用与实际状态，`workflow_app_configure` 按 `deployment.revision` 设置默认入口和顺序，`workflow_open` 打开入口，`workflow_apps_show` 在终端显示启用应用列表（当前模板上限5项）。排序只影响展示和默认回退，不影响资源执行。应用列表中的确认选择直接打开对应应用。

设备任务沿现有串行通道执行，持续播放在实际结束或正常停止后释放。切换遇到资源占用返回 `resource_busy`，调用者等待结束或正常停止后重试；自动恢复会定期重试。无抢占、优先级队列、强制释放和离线动作重放。

状态分别返回 installed、enabled、installationState、triggerPageActive、busy；恢复故障通过 recoveryError 返回。安装状态可以是 not_installed、disabled、offline、standby、recovering、blocked、ready；安装完成不代表正在播放。


## 应用具名操作与输入入口（2026-10-31）

已加入 operations、exports、invoke 和当前 device_event 页面附加 buttonBindings，菜单、按钮和外部调用可复用具名操作。Agent 新增 workflow_get_operations、workflow_invoke、device_get_inputs，以及受限 HTTP 凭据签发、查询和撤销。外部操作只使用安装冻结修订，运行记录带来源和操作名，HTTP 凭据仅授权指定操作。V33 新增外部凭据摘要及作用域记录。

device_simulate_input 已开放校验入口，但终端未实现输入注入与关联回执，明确返回 terminal_support_required，不执行替代动作。固件未修改；所需终端配合及完整接入说明见应用输入与外部交互文档 APPLICATION_INTERACTIONS.md。


## 主动领取的自定义处理任务（2026-11-01）

已实现处理器登记与修订快照、受限执行端凭据、任务领取/续租/结果提交、持久等待和工作流续接。MCP 通过 processor_get_contract 获取开发契约；process 步骤把阶段JSON输入交给处理器，结果作为 steps.<id>.<必填字段> 供后续使用。无需公网IP或外部Web服务，执行端主动访问平台即可。

同一应用等待时不再保留设备执行位置，设备资源仍按实际消费正常释放；用户可切换应用，结果回来后不抢占，需要恢复前台并显式继续的情况通过 result_ready 和原因说明。工作流等待不占执行线程。默认不重投未知效果，允许安全重试的处理器才有限重投。

实现边界、MCP操作、本地Python执行器和外部依赖说明见 [自定义处理任务与工作流续接](PROCESSING_TASKS.md)。终端固件未修改；按键模拟、按住说话控制及自动唤醒离线Agent仍不在本轮实现范围。

## 按钮名称（2026-11-25 同步）

Studio 与 MCP 显示名称统一为 A（plus）、B（pwr）、C（boot）。`device_get_inputs` 返回可读名称与原始事件；工作流及 Studio 契约提供 `buttonPresentation`。协议绑定继续使用 `button.plus.*`、`button.pwr.*`、`button.boot.*`，具体可用性以设备声明为准，不能按显示名称推断 C 键可配置。详见[输入发现与按键映射](APPLICATION_INTERACTIONS.md#输入发现与按键模拟)。
