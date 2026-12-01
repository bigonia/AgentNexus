# 默认首页与 Agent 执行态接入

日期：2026-11-27。状态：首轮源码已实现待终端构建和真实客户端联调，未提交、未刷机；编译触发本地后端DevTools自动重载，目前sd1的UI5会被新平台UI6协商拒绝，需同步更新固件。需求与视觉参考见[首页设计指导第七节](PLATFORM_FEATURE_REDUCTION.md#七待办预设-ui-重设计与默认首页)。

## 用户看到什么

开机或重连显示默认首页：AgentNexus、Start、对话引导和“双击 + 选择应用”。首页与平台应用选择菜单共用 `nexus-home` 空规则组；打开选择菜单不新增互动规则组，仅在进入互动应用时安装该应用的规则，避免菜单导航因终端规则组容量耗尽而失败。导航接收、菜单显示成功和失败原因记录在平台 INFO/WARN 日志中。首页不建立应用安装记录；APP 列表独立，第一项“首页”可重新进入。LCD085 固定 PLUS 双击返回选择页，不再配置额外返回手势。退出互动应用会清理它的页面输入及录音/播放；后台安装和共享资源传输不因导航自动取消。

首页与应用构建共用四种通用模板，不需要安装 Lua 原型：

| 模板 | 参数 | 用法 |
| --- | --- | --- |
| text_section | title 可选，text 必填 | 初始引导、说明、结果 |
| menu_section | title 可选，items 1～5项 label/token | 终端每屏3行，PLUS短按下一项、PWR短按确认 |
| metrics_section | title 可选，items 1～4项 label/value/unit? | 第一项主值、其余辅助信息；主值为字符串，数字七段显示，非数字或过长时回退字体与滚动 |
| status_section | state=doing/success/fail，text 1～64 UTF-8字节 | Thinking、Loading共用doing；Success/Fail用同一契约 |

所有状态光晕在终端本地循环1600毫秒，切页销毁，不经平台逐帧下发。Thinking 属于非临时展示，保持到本轮结束或5分钟超时，不自动回退；结果页按临时展示处理，默认10秒后回到设备默认页（仍在前台且页面未被替换时；用户已切走则不抢屏）。其他前台页面继续使用现有展示时长控制。

指示灯与状态页同色板联动：Thinking 呼吸灯（首页强调蓝）、成功闪绿、失败/中断/超时闪红；结果闪灯约4秒后熄灭，页面结果继续保留。离开首页（切应用、选择页、调试页）立即熄灯；设备未声明 `feedback.rgb.set` 时不联动。灯效同样是终端本地动画，平台只下一次颜色与模式，不逐帧下发。设备重连或平台重启后回到首页时补发一次关灯，避免上一轮的本地灯效残留。

## 客户端 Hook 如何上报

MCP连接只提供调用能力，不自动提供整个对话生命周期。客户端运行程序负责将自己的开始、结束、失败和中断事件转为以下请求，不让模型逐轮生成状态调用。

使用已有具备**执行权限**的 Agent Token：

```http
POST /api/v1/sdui/agent/home/execution
Authorization: Bearer <Agent Token>
Content-Type: application/json
```

```json
{
  "deviceId": "真实设备ID",
  "sessionId": "客户端会话ID",
  "turnId": "本轮唯一ID",
  "startedAt": 1795740000000,
  "state": "started",
  "text": "Thinking"
}
```

上例时间戳为结构示意，实际必须取本轮开始时的当前 Unix 毫秒时间。结束请求保持 sessionId、turnId、startedAt 三项不变，仅改变 state 和可选文案。每个新轮次 startedAt 严格递增；客户端/平台时钟应同步，超过平台时间一分钟的未来时间会拒绝。

| 客户端事件 | state | 默认反馈 |
| --- | --- | --- |
| 开始处理用户本轮请求 | started | Doing / Thinking |
| 正常结束 | completed | Success / OK! |
| 明确失败 | failed | Fail / Failed |
| 用户取消或中断 | interrupted | Fail / Interrupted |

响应的 `ok=true` 表示上报已处理；`displayed=true` 才表示本次实际下发了页面。重复/过期事件返回 `stale_or_duplicate`，其他应用前台或开始前已切换首页返回 `home_not_foreground`，本轮动画被后续内容或导航替换返回 `view_changed`。正常结束不能宣称业务结果一定成功，客户端需要将已知失败映射为 failed。

MCP同一入口：先发现 `page_report_execution`，再 `nexus_execute(operation="page_report_execution",arguments={...同上})`。`nexus_guide(topic="home")` 提供简短场景指导。使用Hook API仍逐次验证Token执行权限、设备归属和在线状态。

客户端Hook可以调用[上报脚本](../../../scripts/agent-home-hook.py)：配置环境变量 `ANX_HOME_BASE_URL`、`ANX_HOME_TOKEN`、`ANX_HOME_DEVICE` 后执行：

```sh
python3 scripts/agent-home-hook.py --state started --session-id SESSION --turn-id TURN --started-at START_MILLISECONDS
python3 scripts/agent-home-hook.py --state completed --session-id SESSION --turn-id TURN --started-at START_MILLISECONDS
```

上面参数是客户端运行时替换的占位符，不是可直接使用的值。脚本只接收标准化参数，不猜测各家Hook原始输入格式，也不改写本机Codex或其他客户端配置。客户端需从实际Hook事件中取到会话和本轮ID，保存本轮开始时间，并在结束时带回；若客户端没有稳定turnId，需要在开始事件生成唯一ID并由该轮运行上下文传递。不能在结束时随便读取“最近一轮”文件，否则旧轮结束会误结束新轮。

DeepSeek Harness 已通过 `@deepseek-ai/dsh-hooks-codex` 桥接接入：`UserPromptSubmit`→`started`、`Stop`→`completed`，由客户端适配器保存本轮 `startedAt` 并在结束时带回，并按会话 `cwd` 限定只对 AgentNexus 工作区上报；失败/中断没有独立钩子事件，中断轮次可能停在 Thinking 直到5分钟超时。适配器在两处受约束：钩子在客户端沙箱里运行，只能写工作区和 `/tmp`（`~/.dsh` 会被拒），所以 `startedAt` 状态与事件日志放 `/tmp/agent-home-hook/`；轮次事件由客户端给出，模型不参与。实测 `started`/`completed` 均 `displayed:true`。其他客户端适配仍待联调。

脚本默认**异步派发**：把事件交给后台进程后立即返回（实测约0.1秒），HTTP 等待（最多15秒，跨公网到 sdui.wavelets.cn 单次约4秒）发生在后台，平台不可达时只丢一次状态反馈，不占用客户端轮次、也不阻断Agent的实际任务。网关类瞬时失败（HTTP 502/503/504、连接错误、超时）会自动重试，间隔2秒、最多3次，避免一次抖动把终端留在 Doing；重复上报由平台按轮次去重。`ANX_HOME_SYNC=1` 可切回同步发送用于调试；`ANX_HOME_LOG` 指定文件后每次上报追加一行结果（`displayed` / `reason` / `rejected` / `unavailable`），便于排查终端没反应的原因。参数或环境变量缺失、配置错误时脚本只写 stderr、**退出码恒为 0**——Codex/Claude 钩子协议把退出码 2 当作阻塞决策，不能用来报错。不要依赖钩子配置里的 `async: true`（DSH 钩子桥接会跳过异步钩子），异步由脚本自身完成。不要向模型回灌Hook输出。不要把API错误盲目转成完成上报。

## 最小控制规则

- 只有前台首页可以被执行态更新，不抢应用、选择页、调试页。
- 单设备维护当前执行及开始时间水位。重复开始不重播，旧轮结束不清除新轮；另一个Token不能结束原Token的执行。
- 每次执行记录状态页的视图版本。之后若Agent已经展示结果，完成消息保留该结果；用户离开再回首页，也不会被旧完成事件覆盖。
- 五分钟未收到结束事件，退出Doing显示Timed out；这是固定等待上限，不等于Agent任务被取消，也不冒充成功。长任务后续可另议心跳，当前不增加业务状态模型。
- 断连/连接接管使旧执行失效；重连显示Start，不自动重放上一轮。进程重启也不恢复上一轮执行。
- Success/Fail是视觉反馈，不对应安装状态；安装/SD传输自动进度本轮未实现。执行态同时联动指示灯，不做声音联动。
- 指示灯长亮兜底：点亮超过10分钟由平台主动关闭，不依赖客户端结束事件。

## 源码与验证边界

平台入口：[HomeExecutionService](../../../src/main/java/com/zwbd/agentnexus/sdui/scene/HomeExecutionService.java)、[TerminalSceneService](../../../src/main/java/com/zwbd/agentnexus/sdui/scene/TerminalSceneService.java)。终端使用兄弟仓库 `SDUI-ESP32-S3/components/lcd085_display_runtime`，按键保留逻辑在业务运行时，LCD085双击回调在board_support注册。管理端同步状态模板预览和固定导航说明。

契约升级为 **Command Schema 11 / UI Schema 7**，平台与终端需一起更新；不保留UI5兼容通道，旧固件会被版本协商拒绝。不要只更新平台后将“在线但未就绪”误判为连接故障。

后端编译通过；执行态覆盖旧轮/重复开始、显式结果保留、离开首页不抢屏、无开始不结束四项用例，并运行已有Schema协商与页面工具用例。管理端执行类型检查和构建。指示灯链路已实测：`doing` 呼吸 → `success` 闪绿 → 约6秒后关闭（日志 `首页状态灯已下发/已关闭`），以终端确认 `feedback.rgb.set` 为成功条件；灯光经 `RgbCommandControl` 令牌保护，避免旧轮清理覆盖新请求。重连补齐关灯也已实测（设备断线重连后回到首页时 `首页状态灯已关闭（重连补齐）`），用于清理断线瞬间未能关闭的灯效。上报脚本异步化已验证：指向不可达地址时 Hook 约0.1秒返回（同步模式需等满15秒超时），参数/配置错误退出码为0、不阻塞客户端。MCP 上报已实测 sd1 完成 Thinking→OK! 下发（`displayed:true`）；DeepSeek Harness 适配器已用真实 Token 走 HTTP 通道实测 `started`/`completed` 均 `displayed:true`（跨公网单次约4秒，异步不影响轮次）。按终端仓库约定未构建固件、未刷机，sd1页面/按键/音频清理、动画流畅度和资源占用均待真实平台联调。本机外部Agent的 Hook 现装在 DSH 侧（`dsh-hooks-codex` 桥接，配置在用户目录，不入仓库）。

字表包含首页固定文案所需汉字，但当前终端工作区缺少 `fonts/NotoSansSC-Regular.ttf` 和部署子集，尝试生成字体因缺少源文件停止。需按终端 `docs/modules/fonts/BASELINE.md` 准备源字体、生成和部署子集，并检查实机缺字；不能靠替换业务文案回避。

## 首页业务化与临时展示（设计讨论，2026-11-27）

### 已定

1. 首页是设备的默认页，由平台内部实现。**更正（2026-11-30）**：原文写"Studio 业务配置已合并，旧的编辑/编排实现不再使用"，与当前代码不符。首页 `home_demo` 本身就是 Studio 定义，经 `BusinessDefinition` → 编译冻结 → 部署快照 → `FlowRuntimeService` 续接运行；`studio_*` 创作与部署操作仍在 MCP 目录中，前端 `/businesses/:id` 仍是业务编辑器。未完成的只是"切换到 `sdui/app` 统一内核"这一步，旧线仍是现行运行入口。
2. 业务页不受"临时展示"规则影响。
3. 页面展示默认按临时处理；是否非临时由客户端在展示/状态上报中声明，不由平台按状态写死。

### 通用实现（已落地）

- 状态页按状态给缺省：Thinking 非临时（保持到结束/超时），结果临时（默认10秒后回默认页）；客户端声明字段的具体协议后续确认。
- 结果到期回退条件：仍在前台且页面未被替换，否则放弃回退、不抢屏。
- 覆盖首页的临时展示（show_content / notify 的 display 通道）到期也回默认页；之前实现会跳过首页导致内容常驻，已修正。
- 指示灯长亮兜底：点亮超过10分钟主动关闭。
- 首页渲染保持平台内部默认页，不做首页编辑。

### 本轮真机测试（2026-11-28）

- 执行态：started 显示 Thinking 且超过临时时长仍保持（15秒后仍在）；completed 显示 OK!，10秒后回默认页；灯 doing 呼吸 → success 闪绿 → 约6秒熄灭。
- UI：文字页、metrics_section 正常显示；menu_section 被拒（菜单选择需 menu_select 工作流，符合平台规则）。
- 音频：speak 成功（102 帧 / 89790 字节，`audio_received`）；set_volume(60) 获终端确认；notify 的 display/speech/light 通道均成功，light 提示后自动关灯。
- 修复：TTS/STT 的 ffmpeg 可用性原先只检查一次且失败永久缓存，曾导致 TTS 一次性禁用；改为 30 秒后重试。
- 待查：notify 的 display 通道契约写“默认3秒恢复主页面”，实测恢复时机与 show_content 一致（约10秒），需对齐实现或改契约文本。

## 真实复杂首页（首页演示业务，2026-11-28）

2026-11-30 首页入口修复：应用选择中的“首页”、开机/重连和默认页恢复统一优先进入当前设备已部署生效的 `home_demo`，执行冻结部署的初始化流程，展示完整调试首页。通过 `sdui.home.business-id`（环境变量 `SDUI_HOME_BUSINESS_ID`）指定首页业务；没有可用的首页业务时展示内置引导页。只选择本机业务或镜像业务，并要求有初始化入口；不读取未部署的编辑内容。有初始化流程的业务不再先显示“已选择”占位页。此修复已通过编译及定向路由测试，物理终端菜单操作尚未验证。

以业务定义实现"复杂首页"样例，兼作能力验证与设计指导。业务 `home_demo`（revision 12）已部署到 sd1：开机/重连进入 **dash 仪表盘**（metrics）→ B 键进入 **功能菜单** → UI 样例 / 灯光秀 / 录音回放 / 录音转写 / 播放音乐；「UI 样例」是二级菜单，含文本 / 状态 / 骰子 / 返回（多种模板）。

scene 记账已修正并双侧对齐（`41e127e` + `7540f71`）：终端的 scene = 页面（菜单项/按键归并到页面），部署侧与评审侧都改按页面记账。本业务 11 个环节归并到 7 页（dash + 功能菜单 + UI 样例子菜单 + 文本/状态/骰子/录音转写 4 个结果页），scene 占用 7/8，绑定 15/16。这使"多级菜单 + 多页样例"在单一业务里可落地。

### 踩到的两处平台约束（设计指导）

1. **scene 上限 8**（`application.yml max-scenes` 与终端 `LCD085_MAX_SCENES=8` 一致），每台设备整机共享。平台首页（`nexus-home`，`TerminalSceneRegistry` 场景管理默认开启）恒占 1 格，故**业务可用 7 格**——额度校验（`SceneBudget.businessSceneLimit()`）已预留这 1 格，否则 8 个业务页会以「规则组数量 9 超过上限 8」的下游投影错误失败，而非在配额检查处给出可定位错误。多级菜单 / 多页面在单一业务里装不下；要更复杂需放开固件+平台上限或换记账方式。
2. **菜单业务原本部署不过去**：菜单绑定 trigger 被编译成硬编码 `platform.trigger.menu`，与设备 Schema 规范化的逻辑 id `platform.trigger` 精确匹配失败。已修（`438a1bd`）；随后菜单项 token（`@flowKey`）在渲染时替换成部署签发的上报 token（`cce62b3`），打通「终端上报 → 反查环节 → 跑流程」。

### 验证状态

- 业务已部署：设备重连后 init 显示 dash 仪表盘（view state 确认），菜单项 token 在渲染时替换为 `rt_…` 上报 token。
- 单元测试通过：PlatformStepExecutor / FlowRuntimeServiceUiShow / Recording / MirrorDeployment / HomeExecutionService / BusinessConfigChecker。
- 真机组件验证：dash 显示、菜单 token 替换、灯效播放、音频播放（小星星）、麦克风采集（debug 录音归档 508928 字节 / 11.5 秒）均已在设备上确认。
- 待真机：物理按键点选菜单项（平台无输入注入），逐项跑通 UI/灯光/录音回放/录音转写/播放音乐。
- 菜单点选链路（2026-11-30 修复）：真机串口日志确认终端**正确上报**了菜单选中（`Trigger: ... binding=menu_native` + `Interaction report: queued=1 token=<len=27>`），但平台没续接。根因是菜单项环节的 report token 在 `configOf` 里被压成 wire 上的 `platform.trigger`，与**外部触发**同 id；`FlowRuntimeService.resolveReport` 一看到 `platform.trigger` 就按「已有活动外部调用的续接」处理，菜单项找不到活动调用而被静默丢弃。已修（`d4bcf44`）：只有入口 `isExternal()` 为真的环节才走外部续接路径，菜单项按普通交互续接。
- STT 转写：已安装多语言 whisper 模型（`ggml-tiny.bin`）并实测 whisper-cli 中文转写可用；「录音转写」环节（menu.item.4 → ui.show 录音页 → audio.record → ai.stt 平台转换 → ui.show 结果页绑 text）已进演示。此前部署报「规则组数量 9 超过上限 8」的根因**不是**菜单项归并（调试日志确认 11 个环节全部正确归并到 7 页），而是平台首页 `nexus-home` 恒占 1 格未在额度校验中预留——已修（`SceneBudget.PLATFORM_HOME_SCENES`，三处额度校验统一预留），并把演示从 8 页压到 7 页（指标模板已由 dash 仪表盘演示，`page_metrics` 让位给 `page_stt`）。

## 2026-12-01 统一安装首页

上述 home_demo 恢复路径已随统一内核切换退出。首页通过设备的 homeInstallationId 指向统一冻结安装；未配置时使用系统首页。重连只展示固定初始页，不重放 open。SDUI_HOME_BUSINESS_ID 不再生效，旧定义不自动转换。详见[主链路切换记录](../2026-12-01/UNIFIED_WORKFLOW_CUTOVER.md)。
