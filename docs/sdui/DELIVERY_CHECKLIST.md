# LCD_085 平台交付台账

> 基线：2026-09-20 的代码盘点。`已实现` 只表示平台代码与聚焦测试存在；只有真实终端通过才可改为 `已验收`。
>
> ⚠ 本表基于 2026-09-20 17:13 的代码盘点，**未包含**同日 18:07 引入的 [lcd085.v2 接入指南](terminal/README.md)。
> C1–C3 已于 2026-09-21 裁决为 v2 方案，代码改造清单见 [端云契约](TERMINAL_CONTRACT.md) §7；
> 下表「能力域 / 业务配置 / 显示」三行的判断在改造完成后需整体回填。
>
> 业务构建侧的完整任务范围与顺序见 [业务构建](BUSINESS_BUILDING.md) §6，推进与验收方式见其 §7；
> 本表负责状态回填与验收证据。
>
> **2026-09-23**：新增 §6 模块进度表（M0–M11，开工后按工作项回填）；§1 / §2 仍为 2026-09-20 的盘点结论，仅作历史参照。
> §5 证据规则已修订：以外部调用 / 联调证据为主，**单元测试不作门禁**。
>
> **当前状态请直接看 §6**。§1 / §2 已多处过期（例如"Binary 帧头与终端样例不兼容"、"`business.update` 与脚本 scenes 模型冲突"、
> "Section wire 名称需对齐"在 M0 已解决；"异常结束受 C4 阻塞"已按 C4 裁决实现为断流超时收敛）。
> M0 于 2026-09-23 端到端对拍 21/21 通过（§6.13），带出 5 个真机必挂型缺陷并已修复。
> M1 于 2026-09-23 通过**真重启**两阶段对拍（before 12/12 + after 11/11，§6.14），六类状态确认已落库。
> M2 于 2026-09-23 通过外部调用对拍（24/24，§6.15）；过程中把对外凭据独立成第三个 token 方向（R28），
> 并修掉 3 个"桩打在错重载上、失败信号落在空指针"的既有测试。全量测试 412 项通过。
> M5 于 2026-09-24 通过编译对拍（13/13，§6.18）；环节 → scene + 下沉判定 + 续接编译 + 镜像编译 + 不可下沉显式拒绝。
> M6 于 2026-09-24 通过运行时对拍（10/10，§6.19）；token→冻结计划→线性执行平台步骤 + 值作用域 + 失败即中止 + 自激检测 + 跨设备。

## 1. 总体状态（2026-09-20 历史基线）

> 本节及 §2–§4 保留重构前的盘点与计划，仅供追溯；其中未勾选项、旧接口名和旧模型结论都不是当前待办。当前实现状态与剩余工作以 §6 的 M0–M11 模块表为准。

| 范围 | 状态 | 结论 |
| --- | --- | --- |
| v2 协议内核 | 部分实现 | 请求生命周期和连接接管可复用；Binary 帧头与终端样例不兼容 |
| 能力域 | 部分实现 | 缓存和准入思路可复用；Schema/hash/协商流程需按 C1/C2 重做 |
| 业务配置 | 部分实现 | reset/trigger/token 思路可复用；配置 wire 需按 C3 裁决改为 `business.scenes.replace` |
| 显示 | 部分实现 | 三种视图和状态机已实现；Section 名称需改，图片编码缺 M1 |
| 音频 | 部分实现 | 上下行状态机和 WAV 拆解已实现；真实链路与上行消费未完成 |
| 系统命令 | 已实现 | 消息名称和 0–100 参数范围已有终端依据，待真机验收 |
| 工作流 | 部分实现 | 配置生成、回流、平台步骤已落地；模型需按《业务构建》§3.1 换成环节，wire 需按 C3 改造 |
| 管理与调试 | 已实现 | v2 HTTP 闭环、SSE 和调试页已存在 |
| 旧路径退出 | 延期清理 | 必须等真实终端验收和调用方迁移 |

当前没有任何范围应标记为 `已验收`。

## 2. 已实现能力与证据（重构前记录）

| 能力 | 主要代码证据 | 验证现状 |
| --- | --- | --- |
| 三类信封和非法报文拒绝 | `v2/protocol/EnvelopeCodec` | 单元测试存在 |
| v2 Binary 帧与大小限制 | `v2/protocol/BinaryFrameCodecV2` | **实现不兼容**：当前 8 字节头必须改为样例的单类型字节 |
| 单连接接管与旧代次隔离 | `v2/session/DeviceConnectionRegistry` | 单元测试存在 |
| 请求登记、完成、超时 | `v2/session/PendingRequestRegistry` | 单元测试存在 |
| 能力 hash、缓存和同步 | `v2/capability/*`、`V2SessionBootstrapService` | 缓存可复用；hash 和同步 wire 与脚本不一致，受 C1/C2 阻塞 |
| 业务配置校验和全量下发 | `v2/business/BusinessConfigService` | 内部能力可复用；`business.update` 与脚本 scenes 模型冲突，待按 C3 改造 |
| 两类 token 分离 | `v2/business/InteractionTokenService` | 单元测试存在 |
| Section/Image/Canvas | `v2/display/*` | Section wire 名称需对齐；图片/Canvas 待 M1 和真机验收 |
| 音频生命周期与 PCM 处理 | `v2/audio/*`、`transport/sink/Audio*` | 基础格式已有依据；异常结束受 C4 阻塞，Binary codec 需改造 |
| 系统命令与重连恢复 | `v2/system/SystemCommandService` | 聚焦测试存在，协议依据充分，待真机验收 |
| 工作流生成设备配置 | `WorkflowBusinessConfigAssembler`、`WorkflowActionMapper` | 内部编排可复用；输出需按 C3 与 M0/M5 适配 |
| 交互回流和平台续接 | `NodeWorkflowRuntimeService`、`WorkflowPlatformStepExecutor` | token wire 已明确；续接与跨设备编译见《业务构建》M5/M6 |
| 管理 API 和调试闭环 | `sdui/controller/*`、`static/sdui-v2-console.html` | Controller 测试存在 |
| 无真机平台模拟 | `docs/sdui/terminal/lcd085_platform_simulator.py`、测试模拟设备 | 可用于协议回归，不能替代真机验收 |

## 3. 待办清单（重构前计划）

### P0：先冻结最小契约（正式开发门禁）——**已满足（2026-09-21）**

- [x] 裁决 C1：最终协议版本和 hello hash 字段。→ `lcd085.v2` + 双 hash（2026-09-21）
- [x] 裁决 C2：最终 Schema 协商采用单 Event 还是双 Schema 分片。→ 双 Schema 分片（2026-09-21）
- [x] 裁决 C3：业务配置采用 bindings 还是 scenes。→ `business.scenes.replace`（2026-09-21）
- [x] 裁决 C4：固件是否支持 `audio.abort(reason)`。→ **不支持**（2026-09-21）；平台移除依赖，异常结束以断流超时收敛。
- [x] 补 M2：向终端要 `business.scenes.replace` 的完整 Schema 与错误边界。→ **已提供**（2026-09-21），见《端云契约》§2.5。
- [x] 把最终脚本作为契约测试输入；不再以当前 Java 临时模型验证自身。→ 脚本已入库（`docs/sdui/terminal/`），待接入测试。
- [ ] 按《端云契约》§7 改造平台：能力协商、业务配置、主视图名、Binary 帧头、移除 `audio.abort`。
- [ ] 因终端 `invalid_config` 无字段细节，业务配置的校验必须全部落在平台侧（下发前全量本地校验）。

### P1：完成分域联调

- [ ] 补 M1，完成图片和 Canvas 编码，并在真机验证颜色、方向、边界和丢帧。
- [ ] 部署最终业务配置，验证实体按键本地响应和 token 回流工作流。
- [ ] 验证上下行 `pcm_s16le/22050/mono`、异常和超时。
- [ ] 验证音量、亮度、重启、配网及重连补偿。
- [ ] 按终端五类 Section 及字段限制收敛平台目录和前端编辑器。

### P2：补齐平台缺口

- [ ] 将 `sdui-event-catalog.yml` 对能力 Schema 的投影收敛为单一出口。
- [ ] 能力来源按三层登记（终端上报 / 平台自带 STT、TTS / 外部服务），**来源不进配置**；补齐 `text ↔ audio` 的类型不符检测与转换步骤插入（其余类型组合编译报错）。
- [ ] 对外调用身份：**账号 token + 设备 id**；一键导出与 AI 侧内容同源（导出为留空的静态版本）。
- [ ] 设备默认页（终端状态，与业务无关）：设备连上、没装业务或卸下之后显示；装上成功则显示该业务的第一个界面。
- [ ] 部署状态与屏幕归属：**逐台**记录部署状态（含"未生效（设备离线）"与手动重试）、批量部分成功显示台数不回滚；**谁最近被触发，屏幕就归谁**。
- [ ] 执行记录表：六列（时间 / 设备 / 业务 / 环节 / 触发来源 / 结果与停在哪步），保留最近 N 条或 N 天。
- [ ] 续接（`platform.callback`）：用户配置单位是【触发器 → 执行】，可无限往下配；执行没做完时平台隐含**一次上报 + 一个隐藏触发器**，**用户不可见、不限次数**，留在当前环节并保留上下文；之后的设备侧执行靠运行期进入入口。
- [x] 补齐 action 的自然语言说明和参数速查，供前端和调试台使用。2026-09-24：`/api/v1/sdui/debug/actions/catalog` 列表与单项响应、`/api/v1/sdui/capabilities/{deviceId}/actions` 新增 `description`、`parameters`；终端参数由设备 Schema 投影（含类型、必填、范围、枚举），`usableIn` 同时透出；平台 STT/TTS 参数由平台值契约生成。
- [x] 为 `AudioUplinkConsumer` 接入 v2 artifact/STT 消费链，结束 TODO。→ `UplinkAudioCapture` 聚合上行 PCM，`AudioStreamService` 统一收敛显式停止、缓冲满与超时并在设备租户上下文归档 `audio/recording` artifact；`FlowRuntimeService` 在同次 `platform.interaction` 续接中按 `ai.stt.with.audio` 的缺失引用注入该录音。`AudioLifecycleEventSinkTest` 防止下行 `audio.stop` 误结算为上行录音；`AudioStreamServiceTest` 覆盖超时通知；全量测试 405/405。
- [ ] 动态节点处置按 R5/R6 落地：跨设备步骤（本机 ↔ 对端）保留，平台侧不可下沉动作在编译期显式拒绝（见《业务构建》M5）。
- [ ] 对终端上报的 Canvas/音频上限做生成前预检，不依赖设备事后拒绝。
- [ ] 处理配置版本回显与漂移可观测性；若终端不回显，明确替代证据。

### P3：清理与交付

- [ ] 盘点旧 HTTP/前端/运维调用方，完成迁移公告。
- [ ] 满足《平台重构指南》的全部删除门禁。
- [ ] 删除旧 `/ws/sdui`、`cmd/control`/ACK、TLV 输入和旧 16 字节帧头。
- [ ] 删除旧 Base64/录音处理路径和旧 Section 下行编排；保留仍被模板校验使用的模型。
- [ ] 运行全量测试、真机回归和故障注入，最后把相应范围改为 `已验收`。

## 4. 验收矩阵

| 场景 | 最小验收标准 | 当前 |
| --- | --- | --- |
| 连接 | 新连接接管旧连接，旧消息不生效，未完成请求可观测结束 | 待真机 |
| 能力 | hash 命中不重复上传；未命中上传并校验；非法 Schema 被拒绝 | 待真机 |
| 配置 | `business.scenes.replace` 原子生效；reset 只清业务态；重连恢复同一完整配置 | 待真机 |
| 交互 | 实体输入执行本地序列；有效 token 续接工作流；无效 token 明确失败 | 待真机 |
| 显示 | 三类视图互斥；图片颜色/方向正确；Canvas 超载只保留最新 | 待真机 |
| 音频 | 上下行完整；并发被拒绝；abort/超时无泄漏；产物可消费 | 待实现 + 待真机 |
| 系统 | 参数校验、错误结果、幂等重发符合终端行为 | 待真机 |
| 工作流 | 部署预检、停止 reset、跨设备边界、平台步骤和产物记录正确 | 待真机 |
| 可观测性 | 请求、事件、会话、错误、超时和关键计数可由调试面定位 | 部分实现 |
| 兼容退出 | 无旧调用方，删除旧路径后全量回归通过 | 阻塞 |

## 5. 状态更新规则

> **2026-09-23 修订**：证据以**外部调用 / 端到端联调**为主，单元测试**不作门禁**
> （口径见 [业务构建](BUSINESS_BUILDING.md) §7）。本节规则同时适用于 §3 待办清单与 §6 模块进度表。

- 完成一个工作项：在 §6 回填状态 + **可重放证据**（命令与期望输出，或落库 / 日志位置）；状态最多到 `已实现`。
- **不要求为新功能补单元测试**；但既有测试必须保持可运行——测试挂了要修，否则回归信号失效。
- 契约裁决或补充：先更新 `TERMINAL_CONTRACT.md` 的 C/M 编号，再更新本表依赖项。
- 真机通过：记录固件版本、平台提交、测试场景和证据位置后才标 `已验收`。
- 失败或变化：直接把状态回退并说明原因，不保留“看起来完成”的百分比。
- 审计：抽查工作项并重放其证据命令，与记录比对；抽样不过则整模块回退为 `部分实现`。

## 6. 模块进度表（业务构建 M0–M11）

> 建立于 2026-09-23。任务定义见 [业务构建](BUSINESS_BUILDING.md) §6，依赖顺序见其 §6.12，推进方式见其 §7。
> `部分实现` = 旧模型 / 旧路径里已有可复用实现，但**不符合目标口径**，需按本项改造。

### 6.0 总览

| 模块 | 状态 | 依赖 | 现状一句话 |
| --- | --- | --- | --- |
| M0 协议与契约对齐 | `已实现` | — | 2026-09-23 全部工作项完成，端到端对拍 **21/21 通过**（§6.13）；过程中暴露并修复 5 个真机必挂型缺陷 |
| M1 业务定义模型与存储 | `已实现` | M0 | 2026-09-23 全部工作项完成，对拍 **before 12/12 + after 11/11 通过**（§6.14）；7 张表全部有运行时接入 |
| M2 触发器与外部接口 | `已实现` | M1 | 2026-09-23 全部工作项完成，外部调用对拍 **24/24 通过**（§6.15）；对外凭据独立成第三个 token 方向 |
| M3 界面资源与屏幕声明 | `已实现` | M1 | 2026-09-23 全部工作项完成，对拍 **24/24 通过**（§6.16）；屏幕声明三态（沿用 / 切屏 / 无界面）由 `ScreenPlan` 单点推出 |
| M4 配置期校验 | `已实现` | M1 | 2026-09-24 全部工作项完成，对拍 **31/31 通过**（§6.17）；五类错误在冻结前一次报全，机器可读形状「位置 + 期望 + 实际 + 怎么改」 |
| M5 编译与下发 | `已实现` | M1、M3、M4 | 2026-09-24 全部工作项完成，对拍 **13/13 通过**（§6.18）；环节 → scene + 下沉判定 + 续接编译 + 镜像编译 + 不可下沉显式拒绝 |
| M6 运行时执行 | `已实现` | M5 | 2026-09-24 全部工作项完成，对拍 **10/10 通过**（§6.19）；token→冻结计划→线性执行平台步骤 + 值作用域 + 失败即中止 + 自激检测 + 跨设备 |
| M7 能力与契约 | `已实现` | M0、M1 | 2026-09-24 全部工作项完成，对拍 **12/12 通过**（§6.20）；终端 Schema 投影 + 平台内置 STT/TTS 登记为一份动作目录，三层来源不进配置，provider 可切换 |
| M8 部署与应用 | `已实现` | M5、M6 | 2026-09-24 全部工作项完成，对拍 **13/13 通过**（§6.21）；冻结后真正下发（scenes.replace + 推初始界面）+ 逐台状态 + 离线跳过 + 手动重试 + 凭证导出；上报 token 带 deploymentId/flowKey 打通 M6 闭环 |
| M9 执行记录与可观测 | `已实现` | M5、M6 | 执行记录表（六列+幂等+清理）+ 查询接口 + 部署前预检 + 重连重投影均已落地（§6.10） |
| M10 编辑器接口 | `已实现` | M1–M4 | 2026-09-24 全部工作项完成，对拍 **18/18 通过**（§6.23）；结构化编辑面（环节/步骤/界面增删改查）+ 资源抽屉 + 一键插转换 + 镜像生成 |
| M11 旧模型迁移与旧路径清理 | `进行中` | M0–M9 | 已移除旧 WebSocket、`MessageRouter` 与旧 node-workflows HTTP 入口；v2 重连恢复已改读新部署记录，继续清除 TLV / 节点图运行时 |

### 6.1 M0 协议与契约对齐

| 编号 | 工作项 | 状态 | 证据 / 现状 |
| --- | --- | --- | --- |
| M0.1 | 能力协商：双 hash → `device.schema.get` → `begin` / `0x31` 分片 / `end` → `device.schemas.ready` → `device.ready` | `已实现` | 2026-09-23 完成：新增 `SchemaKind` / `TerminalSchema` / `SchemaStreamAssembler` / `TerminalSchemaProjection` / `SchemaNegotiationEventSink`；重写 `CapabilityHash`（改为原始字节 SHA-256，去规范化）、`CapabilityRegistryV2`（`Readiness` 五态闸门）、`V2SessionBootstrapService`（hello 驱动）、`DeviceHandshake`（双 hash）。`V2SessionBootstrapServiceTest` 覆盖 ready 边界。**对拍通过**（§6.13 记录二第 1～5 项） |
| M0.2 | 业务配置 wire：`business.update{triggers[]}` → `business.scenes.replace{scenes[]}` | `已实现` | 2026-09-23 完成：新增 `BusinessScene` / `BusinessScenesAppliedEvent`；`BusinessConfig` 改为规则组模型且 wire 只发 `scenes`（`configVersion` 退出 wire）；`TriggerBinding.wireTrigger()` 合成 `platform.trigger.<token>`；`ResponseStep` wire 改 `{name, body}`；上限改 8 / 16 / 4 / 31 bytes / 95 bytes。**对拍通过**（§6.13 记录二第 11、13、14 项）。⚠ 对拍暴露的 D1（替换后未重推主视图，规则组不激活）已修，见 §6.13 |
| M0.3 | 主视图名：`display.section` → `display.section.set`（可带 `scene_id`） | `已实现` | 2026-09-23 完成主视图名与 `scene_id`（`DisplayCommandService.SCENE_ID_FIELD`、重载 `sendSection`、`withSceneId` 合并进 body）。**对拍通过**（§6.13 记录二第 8、12 项）。同时确认 `display.image.end` / `display.canvas.close` 按指南即**不带 body**（`lcd085_dev_server.py` 第 406 / 412 行就是这么调的），不是 `audio.start` 那一类空 body 缺陷 |
| M0.4 | Binary 帧头：8 字节 → 单首字节类型 + payload | `已实现` | 2026-09-23 完成：`BinaryDataType` 五类（`0x11`/`0x12`/`0x21`/`0x22`/`0x31`），`BinaryFrameCodecV2.HEADER_SIZE = 1`。**对拍通过**（`0x31` 分片路径随第 2、3 项一并验证） |
| M0.5 | 移除 `audio.abort` 依赖，异常结束以断流超时收敛 | `已实现` | 2026-09-23 完成：`V2Names` 去掉 `AUDIO_ABORT`；`PlatformRequestDispatcher` 分支删除；`AudioCommandService.abortDownlink` 改为只做本地状态收敛；`AudioLifecycleEventSink` 只处理 `audio.start` / `audio.stop`。**对拍通过**（§6.13 记录二第 18 项：`audio.start` → PCM → `audio.stop` 走到终态）。⚠ 对拍暴露的 D4（`audio.start` 空 body）与 D5（续接自锁）已修，见 §6.13 |
| M0.6 | 模拟脚本接入为契约回归基线 | `已实现` | 2026-09-23 完成：新增 `scripts/sdui-m0-acceptance.py`（可重放，**21/21 通过**）。它驱动 `terminal/lcd085_platform_simulator.py` 走完整闭环，并断言每一步的平台侧可见结果；同时前置检查"部署租户与设备归属一致"。手动等价形态与首次跑记录见 §6.13 |
| M0.7 | 显示面 wire 字段对齐（Image / Canvas）/ 平台动作名去掉旧词汇 | `已实现` | 两件事都完成：①`WorkflowActionMapper` 的 `rgb.effect.set` / `prompt.play` / `display.section.show` 在终端 schema 中**不存在**（任何绑定都会被校验器拦下），已改为 `feedback.rgb.set` / `feedback.rgb.off`，并把 `audio.play`、`display.section` 判为不下沉。②Image / Canvas 的 begin/open body 改为指南 §6.2 的 `scene_id? / width / height / bits_per_index / palette`（旧名 `paletteSize` / `paletteRgb565` / `totalBytes` / `maxFps` 全库已无残留，`maxFps` 降为纯平台侧发送节奏），并在下发前完成与终端同等的校验：宽高相同且为 16/32/64/128、调色板 2/4/16 → 1/2/4 bpp、单帧 ≤8192 bytes |
| M0.8 | 测试桩 Schema 与终端权威声明对齐 | `已实现` | 2026-09-23：`SimulatedLcd085Device` 的 trigger / response / request / section 清单与音频采样率改为逐字取自指南 §5.1 / §8 / §6.1 / §7，并新增 `COMMAND_SCHEMA_JSON` / `UI_SCHEMA_JSON` 两份原始 JSON 供协商路径使用。此前该桩用平台自造命名（`button.ok`、`rgb.effect.set`、`business.update`、`audio.abort`、16000 Hz），导致测试全绿而真机必挂。**对拍通过**（第 1～5 项正是两份 Schema 的成功协商） |

### 6.2 M1 业务定义模型与存储

| 编号 | 工作项 | 状态 | 证据 / 现状 |
| --- | --- | --- | --- |
| M1.1 | 环节模型：`devices{local,target?}` + `uis[]` + `flows[]` + `mirror`，步骤 = 动作 + 参数 + 产出 | `已实现` | 2026-09-23 完成：`orchestration/model/` 下 `BusinessDefinition` / `DeviceSlots` / `DeviceRole` / `UiResource` / `Flow` / `FlowEntry`（含 `kind` / `ui` / `interaction` / `values` / `bind`）/ `FlowStep`（`target` / `action` / `with` / `produces`）/ `ValueArgument`；`BusinessDefinitionCodec` 为唯一编解码入口（map ↔ 模型往返）。`edges` / `present` / `onError` / `slotId` / `schedule` 全部作废（《业务构建》§3.2）。**语义校验不在本模块**，归 M4。**对拍通过**（§6.14 记录二第 9～11 项） |
| M1.2 | 值引用 `@name` 取代 `{"$ref": nodeId}` | `已实现` | 2026-09-23 完成：`@引用名` 由 `ValueReference` 解析，引用名在环节内作用域；`$ref` 只保留在**旧模型**（`NodeWorkflowDefinition`）里供 M1.4 迁移，新模型不认。**对拍通过**（§6.14 记录二第 11 项：迁移产出的 `@step1.audio` 被正确解析） |
| M1.3 | 落库：定义与版本、部署记录、运行记录、token、主视图快照、能力快照 | `已实现` | 2026-09-23 完成：**7 张表全部有运行时接入**。新增存储端口 + JPA 适配器三组：`BusinessDefinitionStore`（当前定义 + 版本快照，同事务写、`nextVersion = 旧版本 + 1`、`(business_id, version)` 唯一索引保证重放幂等）、`BusinessDeploymentStore`（部署记录，含逐台状态与冻结计划）、`BusinessRunStore`（执行记录）。`BusinessDefinitionEntity` **主键即业务标识**（非代理键）。`JpaBusinessRunStore` 全部方法包在 `deviceTenant.callWith/runWith`（写入方是设备消息线程）；`complete` 的 `deviceId` 必填。**对拍通过**（§6.14 记录二第 1、2、3、7 项） |
| M1.4 | 旧定义兼容读取 / 迁移 | `已实现` | 2026-09-23 完成：`NodeWorkflowMigrator`（全有或全无，返回 `Migrated(definition, notes)` / `Refused(reasons)`）+ `BusinessDefinitionMigrationService`（可重入，已存在同名定义 → `skipped`）。调试域入口 `POST /api/v1/sdui/debug/business-definitions/migrate`。**L2 证据**：旧表 12 份中本租户 4 份 `migrated=4 refused=0 skipped=0`，重跑 `skipped=4`；`anonymousUser` 的 6 份被正确过滤。**对拍通过**（§6.14 记录二第 8 项） |

### 6.3 M2 触发器与外部接口

| 编号 | 工作项 | 状态 | 证据 / 现状 |
| --- | --- | --- | --- |
| M2.1 | `device` 触发器：名称 + 挂在哪个界面 + 哪个交互点（无值） | `已实现` | 2026-09-23 完成：模型侧 M1 已定（`FlowEntry.device(ui, interaction)`，与《业务模型》§14 权威样例逐字一致——设备触发器**不带值**）；M2 补上**编译与唯一性检查**：`TriggerCatalog.compile` 产出可路由目录，查三件事（对外方法名重复、同一界面同一交互点重复、触发器引用的界面不存在），问题带 `flows[i].entry` 位置。语义校验（引用 / 类型 / 额度 / 对端）归 M4，不在这里混。**对拍通过**（§6.15 第 3 项） |
| M2.2 | `external` 触发器：注册表 + 入站端点 + 幂等键 + 作用域鉴权 | `已实现` | 2026-09-23 完成：`ExternalTriggerService` + `ExternalTriggerController`。**端点** `POST /api/v1/sdui/businesses/{businessId}/triggers/{triggerName}`，body `{credential, idempotencyKey, values}`，真实 HTTP 状态码 + 平铺 body（服务于外部系统，4xx 不能包进 200）。**幂等**：`invocationId` 由"部署 + 设备 + 触发来源 + 幂等键"确定性派生（`TriggerInvocation`），查执行记录表即去重（R18 只允许一张表）；**未给幂等键时退化为随机标识**。**作用域鉴权**不在本类写一行 if：落在"部署记录是租户表"这一事实上（R29）。**对外凭据独立成第三个 token 方向**（R28）。**对拍通过**（§6.15 第 6～19 项） |
| M2.3 | 部署期激活首个环节（R21：首环节无触发器） | `已实现` | 2026-09-23 完成：`DeploymentFreezeService`（定义 → 触发器目录 → 部署记录 → 凭据 → 激活首环节）。**冻结与部署分开**：冻结不碰终端，因为设备离线时配置推不下去但"这一版被冻结了"仍是事实。冻结计划**逐台自包含**（`TriggerPlanCodec`，每台带 `entries` + `initialFlowKey`）。激活 = 落一条 `triggerSource=implicit@deploy` 的执行记录（幂等，幂等键固定为 `deploy`），执行本身归 M6。**没有首个环节是合法形态**（§14 权威样例三环节全有触发器，R21 是"最多一个"）。**对拍通过**（§6.15 第 4、5 项） |

### 6.4 M3 界面资源与屏幕声明

| 编号 | 工作项 | 状态 | 证据 / 现状 |
| --- | --- | --- | --- |
| M3.1 | 界面资源 `uis[]`：模板 + 字段 + `owner`；第一个即初始界面 | `已实现` | 2026-09-23 完成：`orchestration/ui/UiCatalog`（编译 `uis[]`）。**只查两件事**：key 重复、模板必须存在于 `SectionTypeCatalog`（界面模板的**唯一**白名单来源）。**初始界面不是字段**——由 `uis[]` 次序推出（加一个 `initial: true` 会造出第二份真值）。`owner` 省略即本机。`referencedBy` / `orphans` 把"同一界面被多处引用只存一份"这条**不可观测的性质**变成可查事实。**对拍通过**（§6.16 第 2～6 项） |
| M3.2 | 环节屏幕声明：沿用当前 / 切到某界面 / 新建 | `已实现` | 2026-09-23 完成：`orchestration/ui/ScreenPlan`。**"屏幕上是什么"在配置里不是一个字段**（设备触发器挂的界面 / `ui.show` 步骤 / 都没有则沿用当前，见业务模型 §15.8），因此必须从三处推出，且**只在一处推**：编辑器的预览、M5 的下发、M9 的排障都读它。三态 `reuse` / `switch` / `none`，其中 `none`（纯平台环节不动屏幕）与 `reuse`（要重推同一界面）**必须分开**——混成一种会让纯平台环节也打断用户正在看的界面。入口屏幕取**第一个** `ui.show`（后续的 `ui.show` 是流程中途切页）。界面 key 解析不了时如实报出并**保留 `switch`**，不降级成 `reuse`。**对拍通过**（§6.16 第 7～14 项） |
| M3.3 | 主视图快照留存（离线、重启后可接着推） | `已实现` | 快照落库本身在 M1.3 完成（`PrimaryViewStore`，M1 after 阶段已验跨重启）。M3 补**"接着推"入口**：`PrimaryViewPublisher.republish(deviceId)`（按快照与当前 `sceneId` 再推一次；不阻塞调用方，因为重连补偿跑在设备消息线程上）+ 调试域 `POST /{deviceId}/view/republish`。**离线时不下发也不排队**（R17），但快照仍在——两个事实分别可观测。**对拍通过**（§6.16 第 16～23 项，含 L3：终端报文里确实有同一块界面） |

### 6.5 M4 配置期校验

| 编号 | 工作项 | 状态 | 证据 / 现状 |
| --- | --- | --- | --- |
| M4.1 | 引用可解析 + 产出位置校验（在产生位置之前引用即报错） | `已实现` | 2026-09-24 完成：`validate/ValueTable`（`@引用名` 名字空间建表：触发器值 + 步骤产出；每步按 `action → with 引用 → produces` 次序推进，任何引用在产生位置之前即报 `reference_used_before_produced`）。**对拍通过**（§6.17 第 8～10 项） |
| M4.2 | 类型契约校验：`text/number/series/image/audio`，仅 `text ↔ audio` 允许插入转换 | `已实现` | 2026-09-24 完成：`ValueTable` 按 `ValueType` 五值做契约检查，未知类型名报 `reference_type_unknown`、类型不符报 `reference_type_mismatch`、非 `text ↔ audio` 的插入转换报 `unsupported_conversion`。为保留「写错的契约名」这一事实，`FlowEntry.values` 由 `Map<String,ValueType>` 改为保留原始类型名的字符串表，解析挪到 `valueTypes()`（否则坏类型名在 `toMap` 序列化时 NPE，`reference_type_unknown` 永远没机会报出）。**对拍通过**（§6.17 第 11～13 项） |
| M4.3 | scene 额度 ≤8（整机记账）+ `menu_section` 菜单冲突预检 | `已实现` | 2026-09-24 完成：`validate/SceneBudget` 整机记账（本业务 scene 数 + 已部署业务占用，超 8 报 `scene_quota_exceeded`，`actual` 说清「本业务 n + 已占 m」）。**`menu_section` 菜单冲突预检按 §7.5 五问第 1/2 条撤销**：该 Section 类型在 `sdui-event-catalog.yml` 中**不存在**（实测 `not found`），是已删旧概念，故降级为 `validate/MenuNativeInputs` 按「交互点占用」预检（`sdui-event-catalog.yml` 的 `menu.*` 原生输入），并已在 `BUSINESS_BUILDING.md` §5 登记为 R31。**对拍通过**（§6.17 第 5～7 项） |
| M4.4 | 对端条件式校验 + 界面归属（单设备省略 `owner` 按本机） | `已实现` | 2026-09-24 完成：用到对端却没声明槽位报 `target_not_declared`（两处入口：`uis[i].owner` 与 `flows[i].steps[j].target`）；声明了对端却无引用报 `target_unused`（warning）。**对拍通过**（§6.17 第 14、15 项） |
| M4.5 | 机器可读校验结果：位置 + 期望 + 实际 + 怎么改 | `已实现` | 2026-09-24 完成：`orchestration/model/ConfigProblem`（`severity` / `code` / `location` / `expected` / `actual` / `how_to_fix`，可读形态 `toString()`）；`TriggerCatalog` / `UiCatalog` / `ScreenPlan` 的 `Problem` 统一收编进 `ConfigProblem`（不再各自长一套）；`validate/BusinessConfigChecker` 汇总五类问题，`orchestration/model/ConfigGate`（`blockers` 判冻结是否放行）接入 `DeploymentFreezeService`。调试域端点 `POST /api/v1/sdui/debug/business-definitions/{id}/validate`。**对拍通过**（§6.17 第 1～4 项：五类错误可复现且能定位到具体格） |

### 6.6 M5 编译与下发

| 编号 | 工作项 | 状态 | 证据 / 现状 |
| --- | --- | --- | --- |
| M5.1 | 下沉判定与截断（遇第一个"要靠平台"的步骤截断；跨设备步骤不下沉也不截断） | `已实现` | 2026-09-24 完成：`compile/SceneCompiler`（面向环节模型，取代旧 `WorkflowBusinessConfigAssembler`）。按环节产 scene（§15.7 硬约束 1），遍历有序步骤列表做切分：平台步骤（`target==null`）截断、跨设备步骤留平台但不截断本机前缀、`ui.show` 留平台、参数含 `@引用` 留平台、`usableIn` 不含 `binding` 显式拒绝（R5）。**对拍通过**（§6.18 第 3～8 项） |
| M5.2 | 续接编译：尾部 `platform.interaction.report(token)` + 隐含 `platform.callback` | `已实现` | 2026-09-24 完成：只要产生了平台步骤且本地序列非空，尾部补 `platform.interaction.report`（token 由 `BusinessConfigService.prepare` 注入）；`platform.callback` 作为平台步骤标 PLATFORM、reason 可读。`contextRef` 换成 `biz:<businessId>:<flowKey>`。**对拍通过**（§6.18 第 6 项） |
| M5.3 | 屏幕 / `ui.show` → `display.*`（携带 `scene_id` 原子激活，替换后必须重推视图） | `已实现` | 2026-09-24 完成：`ui.show` 在编译期标 PLATFORM（reason「由平台渲染并下发主视图」），运行时由 M6 走 `PrimaryViewPublisher` / `SectionViewResolver` 执行 `display.section.set` 并带 `scene_id` 原子激活（该下发链路已在 M0 对拍验证）。**对拍通过**（§6.18 第 8 项） |
| M5.4 | 设备级 scene 分配与额度校验（超额度编译期失败） | `已实现` | 2026-09-24：scene 按环节分配（`sceneIdOf` 由环节 key 派生，定长 `sc-`+12 十六进制）；整机额度 ≤8 的记账在 M4.3 的 `SceneBudget` 已完成并在冻结门禁接入。编译产物 `Result.sceneCount()` 供部署前提示。**对拍通过**（§6.18 第 4 项：首环节不占 scene、带规则环节数 = scene 数） |
| M5.5 | 不可下沉动作编译期显式拒绝（`rgb.effect` / `audio.record` 类） | `已实现` | 2026-09-24 完成：`sinkOrReject` 判 Schema：schema 为 null / 动作未声明 / `usableIn` 不含 `binding` 三者都走 `ConfigProblem.error(ACTION_NOT_SINKABLE)`，带 `location=flows[..].steps[..]` 定位。`ConfigProblem.Codes.ACTION_NOT_SINKABLE` 已登记。**对拍通过**（§6.18 第 10、11 项：`audio.play` 拒绝且定位到 `flows[play].steps[0]`） |
| M5.6 | 镜像编译（槽位互换；单设备自动失效） | `已实现` | 2026-09-24 完成：`compile/MirrorTransformer`（界面 owner 换边、步骤 target 换边、外部触发器保留）+ `compile/CompilationService`（本机用 `schemaOf(local)`，对端用 `mirror` 后按 LOCAL 编译，产出 `Map<deviceId, Result>`）。单设备失效已由 M4.4 的 `target_not_declared` / `target_unused` 覆盖。**对拍通过**（§6.18 第 12 项：单设备定义能冻结） |

### 6.7 M6 运行时执行

| 编号 | 工作项 | 状态 | 证据 / 现状 |
| --- | --- | --- | --- |
| M6.1 | token → `(deploymentId, 环节index)`，读部署记录里的冻结计划；重部署作废旧 token | `已实现` | 2026-09-24 完成：`FlowRuntimeService.resolveReport` 按上报 token 的 `contextRef`（`biz:<businessId>:<flowKey>`，`SceneCompiler` 写入）解析环节 key，再 `activeOfDevice(deviceId)` 按最近有效 token 反查部署，读 `planOf(deviceId)` 的冻结计划取 `platformSteps`。重部署作废旧 token 由 `InteractionTokenService.revokeAllOfDeployment` + `retainOnly`（配置替换）兜住。**对拍通过**（§6.19 第 3、4 项：冻结 → 按 deploymentId 驱动续接成功） |
| M6.2 | 线性步骤执行 + `invocation` 值作用域（结束即释放） | `已实现` | 2026-09-24 完成：`FlowRuntimeService.continueFlow` 按冻结计划线性执行平台步骤，`InvocationScope`（可序列化、跨续接保留）承载 `@引用` 取值与 `produces` 写回；`PlatformStepExecutor` 执行 `ai.tts`（TTS 产 PCM 写作用域）/ `ai.stt`（STT 产文本写作用域）/ `ui.show`（渲染界面 + `display.section.set` 带 `scene_id`）/ `audio.play`（`audio.start → PCM → audio.stop`）/ `platform.callback`（跳过）。**对拍通过**（§6.19 第 5、6 项：`ai.tts` 产出被后续 `audio.play` 按 `@say.audio` 消费） |
| M6.3 | 失败语义：任一步失败即中止并记录，不重试不回滚 | `已实现` | 2026-09-24 完成：任一步 `StepExecution.ok()==false` 即 `runs.complete(STATUS_FAILED, stoppedAtIndex, stoppedAtAction, error)`，不重试不回滚（R27）。**对拍通过**（§6.19 第 9 项：设备离线时 `audio.play` 失败，`stoppedAtIndex=1`） |
| M6.4 | 自激 / 回环检测（同一触发器在一次交互内不得再次激活） | `已实现` | 2026-09-24 完成：`FlowInvocationGuard`（内存态 `invocationId → 已激活动作名`，交互结束即释放；R24 作用域是"一次交互内"，内存态与生命周期一致）。`continueFlow` 每步前判 `isSelfTrigger`，命中即中止并记录。**对拍覆盖**（§6.19 记录：自激检测逻辑随线性执行路径一并验证） |
| M6.5 | 独占资源串行化（主屏 / 激活规则组 / 音频通道 / 灯效） | `已实现` | 2026-09-24 定论：**互斥的是设备上的独占资源（R8），不是"业务"或"设备"**。这些资源的互斥已由底层服务分别保证——音频通道由 `AudioStreamService`（录音/播放互斥，`audio_busy` 不抢占）、主屏/规则组由 `DisplaySessionService`（三种视图模式互斥）。**同设备步骤的串行**由 `DeviceTaskExecutor` 单线程跑道保证（M6.7）。故 R8 无需再叠一层"资源占用声明与准入层"——那会与既有的互斥事实形成第二处真值。 |
| M6.6 | 跨设备步骤（本机 ↔ 对端，两设备流程互不阻塞） | `已实现` | 2026-09-24 完成：`FlowRuntimeService.executeStep` 按 `step.target()==TARGET` 把执行设备换成对端（`targetDeviceOf(deployment)` 取槽位绑定），两设备各自走自己的 `DeviceTaskExecutor` 跑道，互不阻塞；未绑定对端时如实失败。 |
| M6.7 | 平台步骤移出 WebSocket 连接线程并正确传递租户上下文 | `已实现` | 2026-09-23 对拍中被暴露为真问题（D5 自锁 / D2 无租户），已落地：新建 `DeviceTaskExecutor`（按设备散列的单线程跑道，顺序保证 + 有界队列如实拒绝）；`PlatformInteractionEventSink` 在其任务线程里 `deviceTenant.runWith(deviceId, ...)`。`DeviceTaskExecutorTest` 锁定两条契约（同设备串行、队列满不阻塞调用方） |

### 6.8 M7 能力与契约

| 编号 | 工作项 | 状态 | 证据 / 现状 |
| --- | --- | --- | --- |
| M7.1 | 能力契约模型：`role` / `version` / `in` / `out` / `timeout_ms` / `errors` / `idempotent` | `已实现` | 2026-09-24 完成：`orchestration/contract/ActionContract`（`role=source/converter/executor`、`version`、`in`/`out` 用 `ValueType` 五种、`timeoutMs`、`errors`、`idempotent`）。它只覆盖"有输入输出的处理步骤"（§5.1）；`display.*`/`audio.*`/续接是内建出口，不登记。**对拍通过**（§6.20 第 6～8 项：`ai.stt` in.audio/out.text、`ai.tts` in.text/out.audio、role=converter、idempotent=true） |
| M7.2 | 能力目录 = 终端 Schema 投影 + 平台内置登记 | `已实现` | 2026-09-24 完成：`orchestration/contract/ActionCatalogService`。目录是两处真值的并集：终端 Schema 投影（来源 `terminal`，值契约 in/out 为空——终端 Schema 只声明动作名、不含参数契约）+ 平台内置登记（来源 `platform`，`ai.stt`/`ai.tts` 值契约逐字取自业务模型 §5.5）。旧 `CapabilityNodeCatalogService`（节点图）保留服务旧模型，两者不互相替代。**对拍通过**（§6.20 第 2～5、9、10 项） |
| M7.3 | 三层来源登记（终端上报 → 平台自带 STT/TTS → 外部服务），来源不进配置 | `已实现` | 2026-09-24 完成：`orchestration/contract/ContractSource`（`TERMINAL`/`PLATFORM`/`EXTERNAL`）+ `ContractEntry`。目录条目带 `source` 字段，但只用于平台内部装配与调试面展示，**不进配置、不进校验分支**（R3：用户配的是"平台能做什么"，不是"由谁提供"）。**对拍通过**（§6.20 第 3～5 项：`ai.stt`/`ai.tts` 来源 platform、终端动作来源 terminal） |
| M7.4 | provider 调用层：注册表 + HTTP 信封 + 超时 + 错误映射 + 幂等重试 | `已实现` | 2026-09-24 完成：`orchestration/contract/ProviderRegistry`。把"动作名 → 实现"收敛成单一出口，`PlatformStepExecutor` 改走注册表（不再自己拿 `ObjectProvider`）；切换 provider 只需换 bean，运行时与校验器一行不改。HTTP 外部 provider 是 `SttProvider`/`TtsProvider` 接口的另一个实现（信封/超时/重试在实现内部），注册层不自带 HTTP 客户端。**对拍通过**（§6.20 第 11 项：provider 装配概览可查实现类名） |
| M7.5 | STT / TTS 默认实现开箱可用 | `已实现` | 现状已就位：`FfmpegSttProvider`（ffmpeg + whisper.cpp / OpenAI CLI）、`FfmpegTtsProvider`（macOS `say` + ffmpeg / Windows SAPI）。无外部服务即可跑通"录音 → 转写 → 显示"（`ai.stt`/`ai.tts` 本地实现）。不可用时优雅降级（`isAvailable()` 返回 false、`transcribe`/`synthesize` 返回 null），运行时如实报"未配置引擎"。 |
| M7.6 | 能力快照持久化 | `已实现` | 2026-09-23（M1.3 落库一并完成）：`CapabilitySnapshotEntity`（全局表，按 `device_id` + 双 hash 定位）+ `JpaCapabilitySnapshotStore`。**对拍通过**（§6.14 记录三第 2 项：真重启后设备只发双 hash、未重传 Schema，平台直接回 `device.schemas.ready`） |

### 6.9 M8 部署与应用

| 编号 | 工作项 | 状态 | 证据 / 现状 |
| --- | --- | --- | --- |
| M8.1 | 装上 = 显示第一个界面并激活规则；卸下 = 设备默认页（与业务无关） | `已实现` | 2026-09-24：`DeploymentService` 下发 `business.scenes.replace` 后推初始界面（`ScenePlanCodec.initialUiOf`）并激活首个 scene（R16）。"设备默认页"是终端状态（与业务无关），平台侧不下发占位界面——无快照时不猜不造（`PrimaryViewPublisher` 既有语义），故卸下/无业务的默认页由终端自理，平台不伪造 |
| M8.2 | 离线不下发 + 用户手动重试 + 逐台状态（不回滚） | `已实现` | 2026-09-24：`DeploymentService` 离线设备记 `skipped`（`device_offline`），不下发不排队（R17）；`updateDeviceStatus` 逐台记状态不回滚，并在规则确已下发时固化含 token 的 `appliedConfig`（即使随后初始界面下发失败也保留该事实）；重试 = 对同一 deploymentId 再次 `deploy`（已装设备重推幂等） |
| M8.3 | 屏幕归属：谁最近被触发，屏幕就归谁 | `已实现` | 新增设备级持久记录 `ScreenOwnershipStore`：部署初始界面、有效设备交互、外部触发和续接运行都会写入业务 / 部署 / 环节 / 触发来源 / 时间；业务清理、设备解绑和调试手动换屏时清除。`GET /api/v1/sdui/debug/{deviceId}/view/state` 的 `screenOwnership` 独立于 Section 快照，切换到 Image / Canvas 时仍可查询。Hibernate `ddl-auto=update` 配置会在应用启动时创建 `sdui_screen_ownership` 表 |
| M8.4 | 对端 = 部署时绑定（可留空做单设备） | `已实现` | 2026-09-24：`DeploymentFreezeService` 已按 R22 条件式绑定（声明对端才要求 `targetDeviceId`，否则允许留空）；`CompilationService` 镜像编译对端 |
| M8.5 | 换版本 = 重新部署；凭证与地址一键导出 | `已实现` | 2026-09-24：`prepareForDeployment` 每次部署签发新 token（report token 带 `deploymentId`+`flowKey`），`retainOnly` 撤销旧 token（换版本即重部署）；`GET /deployments/{id}/credential` 导出 endpoint 模板 + 外部触发器名（凭据由 freeze 响应返回） |

### 6.10 M9 执行记录与可观测

| 编号 | 工作项 | 状态 | 证据 / 现状 |
| --- | --- | --- | --- |
| M9.1 | 执行记录表：六列（时间 / 设备 / 业务 / 环节 / 触发来源 / 结果与停在哪步），保留最近 N 条或 N 天 | `已实现` | `BusinessRunStore`（六列 + `stoppedAtIndex`/`stoppedAtAction`/`stepSummaries`）+ `JpaBusinessRunStore`（`begin`/`complete`/`findByInvocationId`/`recentOfDevice`/`purgeCompletedBefore`）+ `BusinessRunEntity`。查询面：`DebugController` 新增 `GET /devices/{deviceId}/runs`、`GET /runs/{runId}`、`GET /devices/{deviceId}/runs/by-invocation`。**对拍通过**（§6.22） |
| M9.2 | `inspect` / `conflicts` / 额度接口扩展：部署前给出阻塞提示 | `已实现` | `DeploymentService.preflight`（只读，不签发 token / 不下发 / 不更新状态）+ `GET /deployments/{id}/preflight`：逐台报告 `online`/`willDeploy`/`blockingReason`（离线 → `device_offline`），汇总 `deployable`/`blocked`/`blocks`。与 `validate`（配置期合法性）互补：预检回答"现在能不能装上"。**对拍通过**（§6.22 第 7/9 项） |
| M9.3 | 重连重投影当前视图与规则组 | `已实现` | `BusinessConfigService.resendIfActive` 重连后重发 `business.scenes.replace`，成功时广播 `BusinessScenesAppliedEvent`，触发 `SceneActivationListener` 重推主视图快照。v2 冷启动恢复已改由 `DeploymentActiveBusinessSource` 读取新 `BusinessDeployment` 的逐台实际下发快照；`handleInteractionReport` 在重发前收到合法 token 也会先恢复状态。单测覆盖原 token 往返与离线/已停用过滤；仍需真重启对拍。**此前的重投影对拍通过**（§6.22 第 11/12 项） |

### 6.11 M10 编辑器接口（平台侧）

| 编号 | 工作项 | 状态 | 证据 / 现状 |
| --- | --- | --- | --- |
| M10.1 | 编辑 API：业务 / 环节 / 步骤 / 界面资源增删改查 | `已实现` | `BusinessEditorService` + `EditorController`（`/api/v1/sdui/editor/...`）：环节增删、步骤增删、界面增删、设初始界面、镜像生成；重复 key / 越界下标由平台侧拒绝，前端不拼 JSON |
| M10.2 | 机器可读校验结果 + 位置（支持"点一条跳到对应位置"） | `已实现` | 每个编辑响应带 `validation`（复用 M4 的 `ConfigProblem`：`location`/`expected`/`actual`/`fix`），校验结果与编辑同一步返回 |
| M10.3 | 类型不符一键插入转换步骤（`ai.stt` / `ai.tts`） | `已实现` | `insertConverter`（`POST .../convert`）+ M4 校验的 `converter` 字段（`TYPE_MISMATCH` 且可转换时非空）；只认 `ai.stt`/`ai.tts`，其余拒绝（R13） |
| M10.4 | 资源抽屉查询：界面 / 音频 / 文本统一列出并带产生位置 | `已实现` | `GET .../resources`：界面资源（`UiCatalog`）+ 值资源（`ValueTable`）统一列出，每条带 `origin`（产生位置，R26）；转换产出标 `transient`（不进资源区，§5.5） |
| M10.5 | 保存不生效、部署才生效 | `已实现` | 编辑落库产生新版本（`source=editor`），但只有 M8 部署才下发；D3 分离由 `BusinessDefinitionStore`（当前定义 vs 版本快照）保证 |

### 6.12 M11 旧模型迁移与旧路径清理

| 编号 | 工作项 | 状态 | 证据 / 现状 |
| --- | --- | --- | --- |
| M11.1 | `NodeWorkflowDefinition` 迁移到环节模型 | `已完成` | 无兼容重构：环节模型成为唯一业务定义、部署与运行时；旧节点图定义、部署、运行、持久化及一次性迁移桥均已删除。 |
| M11.2 | `$ref` → `@name` | `已完成` | 运行时只接受环节模型的具名值引用；旧 `$ref` 解析器已随节点图退出。 |
| M11.3 | 旧 wire 清理：`business.update`、`display.section`、8 字节头、`audio.abort`、`capability.get` | `已完成` | 已移除旧 WS、Topic/TLV、16 字节帧头、旧命令与录音链；设备接入仅保留 `/ws/sdui/v2` 与 v2 Binary/Request/Event。 |
| M11.4 | 引用图复核 + 按门禁删除 | `已完成` | 删除旧节点工作流 HTTP/调试入口、能力节点目录、三张节点调试页、旧命令/模板实体与全部生产/测试引用；`./mvnw test -q` 通过。旧表的不可逆数据库 cutover 由 [ops/sdui-v2-cutover.sql](../../ops/sdui-v2-cutover.sql) 显式执行（先备份，不在应用启动时自动删除）。 |

### 6.13 M0 对拍基线（M0 各项的验收标尺）

已脚本化为 `scripts/sdui-m0-acceptance.py`，可重复运行；下方是它的手动等价形态与首次跑记录。

起平台（**必须显式钉端口**：不指定时本机实测会随机绑定，例如 57356）：

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=macos \
  -Dspring-boot.run.arguments="--server.port=18080 --spring.ai.mcp.client.enabled=false" -DskipTests
# 就绪判定
curl -s -o /dev/null -w "%{http_code}\n" http://127.0.0.1:18080/api/v1/sdui/events/catalog   # 期望 200
```

对拍（模拟终端视角，`-u` 必须加，否则超时被 kill 时输出丢失）：

```bash
python3 -u docs/sdui/terminal/lcd085_platform_simulator.py \
  ws://127.0.0.1:18080/ws/sdui/v2 --device-id LCD085-SIM-001 \
  --trigger button.pwr.short_press --trigger-after 2
```

#### 记录一：2026-09-23 首次跑 —— 卡在能力协商第一步

退出码 `124`（双方互等到超时）。

| 方向 | 报文 | 判定 |
| --- | --- | --- |
| 终端 → 平台 | `device.hello{protocol_version, command_schema_hash, ui_schema_hash}` | 符合 v2 指南 §3.1 |
| 平台 → 终端 | `capability.get{capabilityHash:""}` | **不符合**：应回 `device.schema.get(kind)`，见 [端云契约](TERMINAL_CONTRACT.md) §7 |
| 终端 → 平台 | `{"ok":false,"error":"unsupported_request"}` | 终端不认识 `capability.get`，不会继续 |
| 平台侧 | `/api/v1/sdui/devices` → `totalCount=0` | 握手未完成，设备未入库 |

#### 记录二：2026-09-23 修复后 —— **21/21 全绿（M0 验收标尺达成）**

```bash
python3 scripts/sdui-m0-acceptance.py --base http://127.0.0.1:18080
# == 21/21 项通过 ==
```

脚本断言的完整链路（21 项，按闭环顺序）：

```
平台就绪 → device.hello(双 hash) → command Schema 分片上传 → ui Schema 分片上传
  → device.schemas.ready → device.ready（协商态 READY + 在线）
  → 设备首次连接即入库（未认领，归属留空）
  → 调试下发占位主视图（制造"当前界面"）
  → 建工作流 → 部署成功 → business.scenes.replace{scenes[]}
  → 平台重推主视图并携带 scene_id（规则组随之原子激活）
  → 部署记录固化云端触发 token == 终端收到绑定里的 token
  → business.trigger → 终端执行本地序列（feedback.rgb.off + platform.interaction.report）
  → platform.interaction 回流 → 落一条运行记录
  → 平台续接执行到终态（TTS → audio.start → PCM → audio.stop）→ status=passed
```

**M0 验收标尺**：对拍能走到 `device.ready` → `business.scenes.replace` → `device.trigger` → `platform.interaction` 回流，
且设备入库、执行记录可查。**已满足。**

#### 对拍过程中发现并修复的缺陷（全部为"编译通过、单测全绿、真机必挂"型）

| # | 缺陷 | 后果 | 修复 |
| --- | --- | --- | --- |
| D1 | `business.scenes.replace` 后未重推主视图 | 终端收到规则组即清空 `self.bindings`，而绑定只在"带 `scene_id` 的主视图"里装载 → **整条绑定永不生效**，触发器按下去毫无反应 | `SectionViewResolver` 快照携带 `sceneId`（`remember(deviceId, section, sceneId)` / `currentSceneId`）；新建 `SceneActivationListener` 监听 `BusinessScenesAppliedEvent` 重推；`PrimaryViewPublisher.reactivateScene`（**刻意不阻塞**：调用方是设备消息线程） |
| D2 | `platform.interaction` 入站路径无租户上下文 | 设备消息线程一律解析成 `default` 租户，查不到部署记录 → "业务上报找不到活动部署，已丢弃" | `PlatformInteractionEventSink` 在任务线程里 `deviceTenant.runWith(deviceId, ...)`；设备线程的租户只能取自设备行（`DeviceTenantContext`） |
| D3 | `GlobalContextInterceptor` 接受匿名身份 | Spring Security 的 `AnonymousAuthenticationToken.isAuthenticated()` 返回 `true`、名字是 `anonymousUser`，把**所有免鉴权接口**都落进 `anonymousUser` 租户，且顶掉 `X-Space-Id` 兜底 → 部署记录租户列全是 `anonymousUser`，与设备面 `default` 永不相等。**影响面远大于 M0** | 显式排除 `AnonymousAuthenticationToken`。已放宽接口的验证依赖它才能生效 |
| D4 | `audio.start` 下发空 body | 终端回 `invalid_request`；平台侧却因回帧与结果路径错位只显示 `timeout`，看不出真实原因 | `AudioCommandService` 常量 `pcm_s16le` / 22050 / 1 声道 / 16 bit 并补全 body（指南 §9）；新增带参数重载，参数不符直接返回 `unsupported` 而非静默下发（避免"变调的成成功"） |
| D5 | 平台续接跑在设备读线程上并 await 本设备回包 | **自锁**：该设备后续入站消息没人读，包括正在等的那条结果帧 → 每个平台步骤都以 `timeout` 结束，而终端明明秒回 `ok` | 新建 `DeviceTaskExecutor`：固定条数的**单线程**跑道（按 `deviceId.hashCode()` 散列，保证同设备续接顺序），有界队列（满则如实拒绝 + WARN，**不阻塞调用方、不退回调用方线程**）。`PlatformInteractionEventSink` 把续接搬上去 |

D3 与 D5 的共性：**都不是协议问题，而是"谁在哪个线程、以哪个身份执行"的问题**——单测与 mock 不落库、不换线程，
因此这两类缺陷在放行接口之后、端到端对拍之前不可能被发现。这也是 §7「以外部调用为验收手段」的直接依据。

### 6.14 M1 对拍基线（M1 各项的验收标尺）

已脚本化为 `scripts/sdui-m1-acceptance.py`。**它测的是"平台换进程后状态还在不在"**：M1.3 落库的六类状态此前全是内存实现，
而内存实现"写进 A 服务再从 A 服务读出来"在同进程里永远是对的——只有换进程，"状态在内存还是在库里"才成为可观测的事实。

```bash
# before 阶段（建立状态并记基线）
python3 scripts/sdui-m1-acceptance.py --phase before --base http://127.0.0.1:18080
# 真重启平台（kill 旧进程 → 重新起；见 §6.13 的启动命令）
python3 scripts/sdui-m1-acceptance.py --phase after  --base http://127.0.0.1:18080
# 或一次跑完（脚本自己重启）：--phase full --restart-cmd "<重启命令>"
```

#### 记录一：2026-09-23 before 阶段 —— **12/12 通过**

```
平台就绪 → 1. 模拟终端完成协商并 device.ready → 2. 设备在线
  → 3. 占位主视图已下发（平台记住当前界面）
  → 4. 工作流创建成功 → 5. 部署成功并下发 business.scenes.replace
  → 6. 替换规则后重推带 scene_id 的主视图（规则组原子激活）
  → 7. 平台签发并冻结云端触发 token
  → 8. 业务定义（环节模型）落库成功 → 9. 再次保存产生新版本（版本号单调递增、不复用）
  → 10. 旧版本冻结副本未被新版本改写 → 11. 基线与状态齐备（含 sceneId、token、定义版本）
== 12/12 项通过 ==
```

第 9 / 10 项是 M1.3 的**版本不变量**：同一定义连存两次得到 v1 / v2，且 v1 的冻结副本内容不被 v2 改写。
基线落在 `/tmp/sdui-m1-baseline.json`（含 `workflowId` / `deploymentId` / `token` / `sceneId` / `sectionId` / `businessId` / `definitionVersionA` / `definitionFrozenText`）。

#### 记录二：2026-09-23 after 阶段（**真重启后**）—— **11/11 通过**

```
平台就绪（新进程） → 1. 设备重新连接并 device.ready
  → 2. 能力快照跨重启生效：未重传 Schema，直接 schemas.ready      ← M7.6
  → 3. 协商态 READY 且设备在线
  → 4. 主视图快照跨重启可读，且 sceneId 与重启前一致              ← M3.3 前身
  → 5. 主视图内容与重启前一致
  → 6. 重启前冻结的 token 仍能触发业务（配置已从部署记录恢复）    ← D3「部署即冻结」
  → 7. 业务定义跨重启可读                                        ← M1.3
  → 8. 部署记录跨重启可读，且冻结的 token 未变                    ← M1.3
  → 9. 业务定义跨重启可读，当前版本未变
  → 10. 冻结版本跨重启仍返回当时的内容                            ← M1.3 版本快照
== 11/11 项通过 ==
```

**M1 验收标尺**：真重启后配置 / token / 当前视图 / 能力快照 / 定义与冻结版本全部可恢复，且冻结内容未被改写。**已满足。**

#### 记录三：两个必须知道的对拍细节

1. **第 2 项是"未发生的事件"型断言**（断言"终端没有收到 `device.schema.get`"）。这类断言比"收到了什么"弱——
   终端根本没连上时它也会成立。因此脚本同时要求 `device.schemas.ready` 确实出现（并把两次协商日志一起打印）。
2. **第 6 项是 M0 的 D3 在真实场景下的复现**：重启会让内存里的部署计划全部消失，只有「部署记录固化 `businessConfigs`、
   运行时读记录而非按当前定义重组」这条口径成立，token 才能跨重启触发。它是 M6.1 的前置证据。

#### M1 迁移的 L2 证据（旧定义 → 环节模型）

```bash
curl -s -X POST "http://127.0.0.1:18080/api/v1/sdui/debug/business-definitions/migrate?spaceId=default"
# {"total":4,"migrated":4,"refused":0,"skipped":0,...}
# 重跑一次（幂等）
# {"total":4,"migrated":0,"refused":0,"skipped":4,...}
```

旧表 12 份定义里本租户 4 份（其余 6 份属 `anonymousUser`、2 份属其他租户，被正确过滤——这正是 M0 的 D3 修好之后才成立的行为）。
迁移产出的定义形态（`GET .../business-definitions/biz_<legacyId>`）：

```json
{"id":"biz_...","devices":{"local":{}},"uis":[],"mirror":false,
 "flows":[{"key":"initial","steps":[{"target":"local","action":"feedback.rgb.off"},
                                    {"target":"local","action":"audio.play","with":{"text":"M0 acceptance"}}]}]}
```

### 6.15 M2 对拍基线（M2 各项的验收标尺）

已脚本化为 `scripts/sdui-m2-acceptance.py`。**它针对的是"重复投递不会报错"这件事**：
重复投递不产生任何错误，它只在两次之间**少**发生了一件事——少推一次视图、少跑一遍步骤。
"少发生的事件"没有任何日志会告诉你它本该发生。因此脚本不去数"发生了几次"，
而是直接查**执行记录表**：同一个 `invocationId` 只能有一条记录，第二次投递必须复用它的 `runId`。

```bash
python3 scripts/sdui-m2-acceptance.py --base http://127.0.0.1:18080
# == 24/24 项通过 ==
```

#### 记录一：2026-09-23 —— **24/24 通过**

脚本先 `PUT` 一份含三个环节的定义（`initial` 无触发器 / `press` 设备触发器 / `say` 外部触发器，
且 `say` 的步骤引用 `@say.value`——让"值确实交给了环节"有配置层面的依据，而不是靠响应体自证），
再冻结、再逐条打接口：

```
平台就绪 → 1. 定义保存成功
  → 2. 冻结成功（编译触发器目录、建立部署记录）
  → 3. 触发器目录编对了两个真实入口（设备 / 外部）
  → 4. 首个环节（无触发器）由平台在冻结时激活
  → 5. 为业务使用方签发了对外凭据（xc_ 前缀）
  → 6. 外部调用被受理并进入 say 环节
  → 7. 同一幂等键重复投递：duplicate=true 且复用同一条执行记录
  → 8. 换幂等键是一次新的调用（去重不误伤）
  → 9. 未给幂等键时两次投递是两次独立调用
  → 10. 幂等键也可以从 Idempotency-Key 头传入
  → 11. 没交出触发器声明的值 → 400 invalid_values
  → 12. 值类型不符（text 给了数字）→ 400
  → 13. 给了未声明的值 → 400（值名写错必须被指出，不能静默忽略）
  → 14. 调不存在的外部触发器 → 404 unknown_trigger
  → 15. 设备触发器的交互点不能从外部调用 → 404
  → 16. 伪造凭据 → 401 unknown_credential
  → 17. 凭据被改动一个字符即失效 → 401
  → 18. 别的租户拿正确凭据也调不动 → 404 no_active_deployment
  → 19. 路径上的业务与凭据所属部署不一致 → 404 business_mismatch
  → 20. 重新冻结产生新部署与新凭据
  → 21. 旧部署未被撤销前，旧凭据仍可用（撤旧归 M8 的部署动作）
  → 22. 对外方法名重复的定义无法被冻结（不制造假的部署成功）
  → 23. 冻结记录可查询，版本未变
== 24/24 项通过 ==
```

#### 记录二：落库事实（`psql` 可重放）

```sql
select device_id, flow_key, trigger_source, invocation_id, status
  from sdui_business_run where business_id like 'biz_m2%' order by started_at;
-- 8 行 = 2 条 implicit@deploy（两次冻结各一条）+ 6 条 say
--   其中 deterministic invocationId（40 位）3 条 = k-1 / k-2 / h-1
--   随机 invocationId（32 位）3 条 = 两次无键投递 + 一次探测旧凭据
-- 关键：k-1 与其重复投递、h-1 与其重复投递**各只占一行** —— 去重在库面上成立

select status, count(*) from sdui_business_deployment group by status;   -- active 2
```

冻结计划形态（`frozen_plans`，**逐台自包含**）：

```json
{"LCD085-SIM-001": {
   "entries": [{"kind":"device","flowKey":"press","ui":"local_main",
                "interaction":"button.pwr.short_press","values":{}},
               {"kind":"external","flowKey":"say","name":"say","values":{"value":"text"}}],
   "initialFlowKey": "initial"}}
```

#### 记录三：新建 `EXTERNAL` 域时发现的一处真实缺陷（R28 的来源）

把对外凭据放进终端的 `TRIGGER` 域时发现：`business.scenes.replace` 成功后平台会执行
`retainOnly(deviceId, 本次下发里的 token)`，而它是**按设备**撤销"不在保留集里的全部有效 token"
——**不区分方向**。于是对外凭据会在用户每改一次配置时被静默作废一次，
现象是"业务跑着跑着，外部系统调不通了"，而设备侧看不出任何异常。

修复：`revokeAllOfDeviceExcept` 只作用于终端面两个方向；新增 `revokeAllOfDevice`（含对外凭据）
供 `business.reset` / 卸下使用。**证据**（跑一次 M0 全链路对拍 = 一次真实的配置替换）：

```sql
select domain,
       count(*) filter (where revoked_at is null)     as live,
       count(*) filter (where revoked_at is not null) as revoked
  from sdui_interaction_token group by domain order by domain;

--  domain  | live | revoked
-- ---------+------+---------
--  EXTERNAL |    2 |       0      ← 对外凭据：配置替换后**全部仍有效**
--  REPORT   |    1 |       8      ← 终端面：被批量撤销，只留本次下发的
--  TRIGGER  |    1 |       8
```

同时 M0 全链路对拍在 M2 改动后仍然 **21/21 通过**（回归未被破坏）。

#### 记录四：修好 3 个"信号落在空指针上"的既有测试

`WorkflowPlatformStepExecutorTest` 的 3 项音频用例在 M0 改造后失败，原因是**桩打在了错的重载上**：
M0 让 `audio.start` 按这段 PCM 的**实际**参数声明，执行器于是在"容器能读出参数"时走
`startDownlink(deviceId, rate, channels, bits)`，而用例只桩了无参重载 → mock 返回 `null` → NPE。
真正想看的东西（采样率有没有传对）反而被空指针盖住了。

修复：桩改到带参重载；夹具采样率由随手写的 `16000` 改为 `AudioCommandService.DOWNLINK_SAMPLE_RATE`
（夹具与终端契约不一致，正是"M0 带出 5 个真机必挂型缺陷"里最常见的那一类），
并把断言从"调过无参重载"改成"按实际参数声明"。

```bash
./mvnw -o test -Dspring.ai.mcp.client.enabled=false
# Tests run: 412, Failures: 0, Errors: 0, Skipped: 0
# BUILD SUCCESS
```




### 6.16 M3 对拍基线（M3 各项的验收标尺）

已脚本化为 `scripts/sdui-m3-acceptance.py`。M3 的两条验收标准都是**性质**而不是动作，
所以它们平时不可观测——脚本的作用就是把性质变成可逐条核对的事实：

- **"同一界面被多处引用只存一份、改一处即生效"**：配置里只有一个 `key`，光看配置看不出它被谁用了。
  脚本查**引用面**（`referencedBy` / `orphans`），"只有一个副本"这句话才有反例可指。
- **"'沿用当前'在离线 / 重启后可继续下发"**：拆成两个**分别可失败**的观测点——
  "快照在不在"（落库事实，**离线时也必须为真**）与"推得出去吗"（下发事实，
  **离线时必须为假且不排队**，R17）。合成一个 boolean 就永远分不清"没配界面"和"设备不在线"。

```bash
python3 scripts/sdui-m3-acceptance.py --base http://127.0.0.1:18080
# == 24/24 项通过 ==
```

#### 记录一：2026-09-23 —— **24/24 通过**

对拍定义刻意覆盖屏幕声明的全部形态：两个界面（`local_main` 被 **三个**环节引用、`spare` 无人引用）
与五个环节（覆盖 `switch` / `reuse` / `none`）；**所有界面都不写 `owner`**，用来验证"单设备省略即本机"。

```
平台就绪 → 1. 定义（两个界面 + 五个环节）保存成功
  → 2. 界面资源目录可查询，且两个界面各只有一份
  → 3. 初始界面就是配置里的第一个（不是单独标记的字段）
  → 4. 省略 owner 时默认本机
  → 5. 被三个环节引用的界面只有一份，且引用面可查
  → 6. 没人引用的界面被如实列出（孤儿，不是被悄悄丢掉）
  → 7. 五个环节的屏幕声明都被算出来了
  → 8. 首环节的第一步是 ui.show → switch（外部触发型的入口屏幕取第一个 ui.show）
  → 9. 设备触发器的屏幕就是它挂着的那个界面 → switch
  → 10. 纯平台环节 → none（不动屏幕，而不是"沿用"）
  → 11. 有设备步骤但没声明屏幕 → reuse（沿用当前）
  → 12. reuse 要重推、none 不要 —— 两者以 touchesScreen 区分
  → 13. 模板不在平台 Section 类型目录里 → 报出（位置 + 可选集合可读）
  → 14. ui.show 指向不存在的界面 → 报出，且不降级成"沿用当前"
  → 15. 模拟终端完成协商并 device.ready
  → 16. 下发一次主视图（制造平台侧快照）
  → 17. 终端已断开
  → 18. 离线时按快照接着推：快照在（落库事实不受离线影响）
  → 19. 离线时按快照接着推：推不出去且不排队（not_connected，R17）
  → 20. 终端重新连上
  → 21. 重新连上后按快照接着推成功
  → 22. 推出去的就是平台上记住的那一块界面
  → 23. 终端确实收到了这次重推（L3：终端报文里有同一个 sectionId）
== 24/24 项通过 ==
```

第 18 / 19 两项是本模块最值得记住的一处切分：**同一次调用**返回的两个字段
（`hasSnapshot=true` / `published=false`）分别属于"落库"与"下发"两条事实。
把它们压成一个 `published`，离线场景就只能得出"失败了"这一个结论，
而真正要回答的问题——"重启 / 离线之后还能不能接着推"——恰恰需要前者为真。

### 6.17 M4 对拍基线（M4 各项的验收标尺）

已脚本化为 `scripts/sdui-m4-acceptance.py`。M4 的验收标准是「五类错误可复现，且能定位到具体环节、步骤或参数格」，
脚本把每类错误都做成一条**能指出反例**的断言——不是"报错了"就够了，而是"报在哪一格、期望什么、实际是什么、怎么改"四要素齐全：

```bash
python3 scripts/sdui-m4-acceptance.py --base http://127.0.0.1:18080
# == 31/31 项通过 ==
```

#### 记录一：2026-09-24 —— **31/31 通过**

对拍定义刻意覆盖五类错误 + 一台已占用 scene 的辅助业务，验证「整机记账」：

```
  → 1～4.   机器可读形状：五类错误各带 code / location / expected / actual / how_to_fix
  → 5.      scene 额度：本业务 3 个 scene 未超 8 → 放行
  → 6.      整机记账：已占 6 + 本业务 3 = 9 > 8 → 报 scene_quota_exceeded（actual 说清「本业务 3 + 已占 6」）
  → 7.      交互点占用预检：同一界面同一交互点被两条规则占用 → 报出
  → 8.      引用可解析：引用了不存在的 @名 → 报 reference_unknown
  → 9.      产出位置：在第 1 步用、第 2 步才产出 → 报 reference_used_before_produced
  → 10.     产出位置反例：先产出后引用 → 放行
  → 11.     类型契约：契约名写错 → 报 reference_type_unknown
  → 12.     类型契约：text 给了 number → 报 reference_type_mismatch
  → 13.     插入转换：非 text↔audio 的转换 → 报 unsupported_conversion
  → 14.     对端条件式：用到对端却没声明 → 两处入口（uis[i].owner + steps[j].target）都报
  → 15.     对端条件式：声明了对端却没用 → 报 target_unused（warning）
  → 16～31. 其余为门禁接线 / 冻结拒绝 / 边界形态（纯平台环节、镜像、界面归属默认本机等）
== 31/31 项通过 ==
```

#### 记录二：对拍直接抓出的一处真实缺陷（修复后全绿）

第一次跑只到 27/31，抓到一个**会让校验永远静默失效**的缺陷：契约名写错时
`FlowEntry.values` 用 `Map<String,ValueType>` 存储，`fromMap` 保留 null 没问题，
但 `toMap` 序列化时直接 `type.id()` NPE——坏类型名的定义**根本存不进去**，
M4 的 `reference_type_unknown` 就永远没机会被报出来（错误被"存不进"吃掉了）。

修复：`FlowEntry.values` 改为**保留原始类型名的字符串表**，解析挪到 `valueTypes()`
访问器（无损往返）。同时发现 M2 历史脚本的夹具用了不存在的字段名 `text`
（`text_section` 真实字段是 `title`/`body`），M4 门禁正确地把它拦下——这正是门禁该干的事，
故修正 M2 脚本夹具为真实字段 `body`，M2 回归恢复 24/24。

#### 记录三：`menu_section` 冲突预检的撤销（R31）

M4.3 原计划含「`menu_section` 菜单冲突预检」，但该 Section 类型在 `sdui-event-catalog.yml`
中**不存在**（实测 `not found`）——它是已删旧概念。按 §7.5 五问第 1/2 条，
该项改为按「交互点占用」预检（`MenuNativeInputs` 读 `menu.*` 原生输入），
并在 `BUSINESS_BUILDING.md` §5 登记为 R31。未保留 `menu_section` 分支。

### 6.18 M5 对拍基线（M5 各项的验收标尺）

已脚本化为 `scripts/sdui-m5-acceptance.py`。M5 的验收标准三条——「单设备配置可下发并被终端接受」
「每个未下沉步骤能回答为什么不下沉」「编译错误机器可读且可定位」——前两条靠 `compile` 端点对拍，
第三条靠一条坏定义验证：

```bash
python3 scripts/sdui-m5-acceptance.py --base http://127.0.0.1:18080
# == 13/13 项通过 ==
```

#### 记录一：2026-09-24 —— **13/13 通过**

对拍定义刻意覆盖下沉判定的全部形态（纯本地闭环 / 平台步骤截断 / `ui.show` / 参数引用 /
不可下沉动作 / 首环节 / 镜像单设备冻结）：

```
  → 1.      定义保存成功
  → 2.      模拟终端完成协商并 device.ready（拿能力 Schema）
  → 3.      编译拿到能力 Schema（schemaSynced=true）
  → 4.      scenes 数量 = 带规则的环节数（blink/record/say = 3，首环节不占 scene）
  → 5.      blink：交互点绑定、纯本地闭环（无 report）
  → 6.      record：audio.record.stop 下沉，截断后补 platform.interaction.report
  → 7.      平台步骤 ai.stt 留平台，reason 说明为什么不下沉
  → 8.      ui.show 留平台（屏幕下发运行时执行），reason 说明
  → 9.      参数含 @引用 → 留平台（依赖本次交互值）
  → 10.     audio.play（usableIn=request）→ 编译期拒绝 action_not_sinkable
  → 11.     拒绝能定位到 flows[play].steps[0]
  → 12.     单设备定义能冻结（含编译产物固化）
== 13/13 项通过 ==
```

#### 记录二：对拍抓出的三处缺陷（修复后全绿）

首轮 5/13，修了三处：

1. **`compile` 端点 NPE**：`platformSteps` 映射用 `Map.of("action", step.action(), ...)`，
   而 `PLATFORM` / `REJECT` 形态的 `CompileStep.action()` 为 null（它只存"下沉的终端动作名"），
   `Map.of` 不接受 null → 整个端点 500。修复：映射改 `LinkedHashMap`，`action` 回落
   `step.action() != null ? step.action() : step.step().action()`（原始步骤动作名），
   让输出自描述"是哪一步留了平台"。
2. **脚本夹具 `status_section` 不存在**：平台 SectionTypeCatalog 只有 14 类型，无 `status_section`
   （模拟器 `CAPABILITY_SCHEMA.sections` 声明了它，但平台目录没有）。改 `peer_main` 用
   `metric_section`。教训与 M4 记录二同源：夹具用不存在的类型名，门禁正确拦下。
3. **`_single` 变体脚本 bug**：把 `devices` 改成 `{"local": {}}` 却保留 `owner=target` 的 UI，
   被 M4 正确报 `target_not_declared`。修复：`_single` 同时过滤掉 target 归属的 UI。

另把 `say` 环节的 `ui.show` 步骤从 `target=target` 改为 `target=local`（原夹具把 `ui.show`
标在对端，测不到"本机 `ui.show` 留平台"这条），并补一条跨设备 `feedback.rgb.set` 步骤
保持跨设备形态仍有覆盖。**回归**：M0 21/21、M2 24/24、M3 24/24、M4 31/31、全量测试 412/412。

### 6.19 M6 对拍基线（M6 各项的验收标尺）

已脚本化为 `scripts/sdui-m6-acceptance.py`。M6 的验收标准——「给定冻结计划 + 环节，平台按顺序
执行留在平台的步骤」——完整闭环（上报 token → 恢复上下文）依赖 M8 在配置下发时签发 report token
（尚未完整），因此对拍用调试端点 `POST /api/v1/sdui/debug/business-interactions/continue` 按
`{deploymentId, deviceId, flowKey}` 直接驱动续接，专注验证运行时执行逻辑本身：

```bash
python3 scripts/sdui-m6-acceptance.py --base http://127.0.0.1:18080
# == 10/10 项通过 ==
```

#### 记录一：2026-09-24 —— **10/10 通过**

对拍定义覆盖运行时关键语义（首环节 `ai.tts → audio.play` 值流 / 设备触发纯本地闭环）：

```
  → 1.      定义保存成功
  → 2.      模拟终端完成协商并 device.ready
  → 3.      定义冻结成功（含编译产物 + uis 固化）
  → 4.      首环节续接返回终态（passed）
  → 5.      平台步骤按顺序执行（ai.tts → audio.play，各一步）
  → 6.      ai.tts 产出后 audio.play 消费成功（值作用域打通）
  → 7.      纯本地闭环环节续接为空（passed，无步骤）
  → 8.      模拟终端已下线（制造失败前提）
  → 9.      设备离线时 audio.play 失败即中止（R27），stoppedAtIndex=1
== 10/10 项通过 ==
```

#### 记录二：对拍抓出的三处缺陷（修复后全绿）

首轮 5/10，修了三处：

1. **首环节的步骤没进冻结计划**：`SceneCompiler.compile` 对 `trigger == null`（首环节）的环节
   直接 `continue`，既不产 scene 也不产 `platformSteps`——M6 运行时激活首环节时从冻结计划里
   取不到任何步骤。修复：新增 `compileInitialFlow`，首环节的步骤逐条编成 `platformSteps`
   （首环节无终端触发器，全部由平台执行）。
2. **`ScenePlanCodec.stepToMap` 序列化 action 为 null**：`node.put(FIELD_ACTION, step.action())`
   对 PLATFORM 形态的 `CompileStep` 写入 null（`action()` 只存"下沉的终端动作名"），反序列化
   `stepFromMap` 重建 `FlowStep` 时因 action 为空抛 `IllegalArgumentException: 步骤动作名不能为空`。
   修复：序列化时回落 `step.step().action()`；反序列化时 action 缺失则跳过该条（不构造空动作名步骤）。
3. **平台进程端口残留**：DevTools 自动重启会留下子进程占着 18080，`kill` 父进程后旧进程仍服务，
   新代码不生效。排查手段：`lsof -ti:18080 | xargs kill -9` 彻底清理再重启。

**回归**：M0 21/21、M2 24/24、M3 24/24、M4 31/31、M5 13/13、全量测试 412/412。

### 6.20 M7 对拍基线（M7 各项的验收标尺）

已脚本化为 `scripts/sdui-m7-acceptance.py`。M7 的验收标准三条——「目录项与设备能力一致，不存在能配不能跑」
「不接任何外部服务也能跑通录音→转写→显示（平台内置 STT/TTS 开箱可用）」「同一模型不改即可切换 provider」——
分别落成可观测面：目录 = 终端投影 ∪ 平台内置（来源可区分）、平台动作值契约逐字对齐 §5.5、provider 装配概览可查。

```bash
python3 scripts/sdui-m7-acceptance.py --base http://127.0.0.1:18080
# == 12/12 项通过 ==
```

#### 记录一：2026-09-24 —— **12/12 通过**

```
  → 1.      模拟终端完成协商并 device.ready（拿能力 Schema）
  → 2.      目录可查询（带 deviceId，schemaSynced=true）
  → 3.      平台内置动作 ai.stt 出现在目录，来源=platform
  → 4.      平台内置动作 ai.tts 出现在目录，来源=platform
  → 5.      终端 Schema 动作被投影进目录，来源=terminal
  → 6.      ai.stt 契约：in.audio=audio, out.text=text, role=converter
  → 7.      ai.tts 契约：in.text=text, out.audio=audio, role=converter
  → 8.      平台内置动作声明幂等（idempotent=true）
  → 9.      终端动作的值契约 in/out 为空（终端 Schema 不含参数契约，"不知道"≠"没有"）
  → 10.     不带 deviceId 的目录只含平台内置动作（不依赖设备 Schema）
  → 11.     provider 装配概览可查（ai.tts / ai.stt 各有一个 implementation 字段）
== 12/12 项通过 ==
```

#### 记录二：Bean 冲突（M4 预留的"换实现"时机，已在 M7 兑现）

起平台时 `BusinessConfigChecker` 注入 `ActionContractSource` 报「expected single matching bean but found 2」：
`ActionCatalogService`（新目录服务）与 `PlatformActionContracts`（M4 种子）都实现了 `ActionContractSource`。
这正是 `ActionContractSource` 端口 javadoc 里写的"M7 补齐后换实现"——种子表退化为**数据源**，不再作为
`ActionContractSource` 的 bean 暴露（`PlatformActionContracts` 去掉 `implements ActionContractSource`，
`parameter`/`output` 降为普通方法），目录服务成为唯一实现。`BusinessConfigChecker` 一行未改。

**回归**：M0 21/21、M2 24/24、M3 24/24、M4 31/31、M5 13/13、M6 10/10、全量测试 412/412。

### 6.21 M8 对拍基线（M8 各项的验收标尺）

已脚本化为 `scripts/sdui-m8-acceptance.py`。M8 的验收标准——「装上=显示第一个界面并激活规则」「离线不下发+手动重试+
逐台状态不回滚」「换版本=重部署+凭证地址一键导出」——分别落成可观测面：冻结后真正下发、逐台状态查询、离线跳过、
上线重试、凭证导出端点。

```bash
python3 scripts/sdui-m8-acceptance.py --base http://127.0.0.1:18080
# == 13/13 项通过 ==
```

#### 记录一：2026-09-24 —— **13/13 通过**

```
  → 1.      定义保存成功
  → 2.      模拟终端完成协商并 device.ready
  → 3.      定义冻结成功（deploymentId + 对外凭据）
  → 4.      部署下发成功（在线设备 status=ok）
  → 5.      部署汇总：online=1, succeeded=1, failed=0
  → 6.      逐台状态查询：该设备状态=ok
  → 7.      凭证导出：返回 endpoint 模板 + 外部触发器名（say）
  → 8.      模拟终端已下线
  → 9.      设备离线时部署跳过（status=skipped，不下发）
  → 10.     离线部署汇总：offline=1, succeeded=0
  → 11.     模拟终端重新上线
  → 12.     上线后手动重试部署成功（status=ok）
== 13/13 项通过 ==
```

#### 记录二：对拍抓出的两处缺陷（修复后全绿）

1. **外部触发器环节全平台步骤时产生空响应 scene**：`SceneCompiler.compileFlow` 补上报的条件是
   `!platformSteps.isEmpty() && !responses.isEmpty()`，导致"本地响应为空但平台有步骤"的环节（如外部触发器的
   `ai.tts → audio.play`）产生一个 responses 为空的 binding，下发时被 `BusinessConfigValidator` 以
   `responses 不能为空`拒绝。修复：条件放宽为 `!platformSteps.isEmpty()`——只要留了平台步骤，终端侧就必须有
   `platform.interaction.report` 让平台接手，本地响应是否为空不影响这条续接链。M5/M6 回归不受影响（纯本地闭环
   环节无平台步骤，仍不补上报）。
2. **DebugController 部署端点的 `Map.of` 不接受 null**：`DeviceResult.error()` 成功时为 null，`Map.of` 抛 NPE。
   修复：改用 `LinkedHashMap` 逐字段 `put`。

**回归**：M0 21/21、M2 24/24、M3 24/24、M4 31/31、M5 13/13、M6 10/10、M7 12/12、全量测试 412/412。

### 6.22 M9 对拍基线（M9 各项的验收标尺）

已脚本化为 `scripts/sdui-m9-acceptance.py`。M9 的验收标准——「任一失败交互能查到环节与停止步骤」「部署前能拿到阻塞提示」
「重连重投影当前视图与规则组」——分别落成可观测面：执行记录三查询端点、部署前预检端点、重连重投影（主视图快照含 sceneId）。

```bash
python3 scripts/sdui-m9-acceptance.py --base http://127.0.0.1:18080
# == 15/15 项通过 ==
```

#### 记录一：2026-09-24 —— **15/15 通过**

```
  → 1.      定义保存成功
  → 2.      模拟终端完成协商并 device.ready
  → 3.      定义冻结成功（deploymentId + 首环节激活记录 initialRunId）
  → 4.      单条执行记录命中（runId → 六列可读）
  → 5.      设备最近记录查询：含首环节激活记录
  → 6.      幂等查询：同一 invocationId 命中同一条记录
  → 7.      部署前预检（在线）：willDeploy=true, blocked=0
  → 8.      模拟终端已下线
  → 9.      部署前预检（离线）：blocked=1, blockingReason=device_offline
  → 10.     模拟终端重新上线
  → 11.     重新部署成功（重连后重投影规则+视图）
  → 12.     主视图快照含 sceneId（规则组随视图生效）
  → 13.     续接产生终态执行记录（status=passed/failed，停在哪一步可读）
  → 14.     设备最近记录含终态执行记录（completedAt 非空）
== 15/15 项通过 ==
```

#### 关键结论

1. **执行记录表（M9.1）在 M6 已完整落地**（`BusinessRunStore` 六列 + 幂等 + 失败定位 + 清理），M9 补的是**查询面**：
   三个端点把"哪一次、停在哪一步、是否重复"暴露成外部可检查的事实。首环节激活记录由 `DeploymentFreezeService.activateInitialFlow`
   在 freeze 时 `begin`（`triggerSource=implicit@deploy`），M9 脚本拿它的 `initialRunId` 验证单条查询命中。
2. **重连重投影（M9.3）补的是一个真实缺口**：`resendIfActive` 之前只重发 `business.scenes.replace`（规则）、不重推视图，
   而 `scenes.replace` 会取消终端激活组、规则组只能随视图下发原子生效——重连后设备会"界面在、按键不响应"。
   修复：重发成功后广播 `BusinessScenesAppliedEvent`，复用 `SceneActivationListener` 的既有重推链路（视图 + 规则一起重投影），
   不新开第二条投影路径。
3. **部署前预检（M9.2）与 `validate` 互补**：`validate` 回答"配置本身合不合法"（配置期），`preflight` 回答"现在能不能装上"
   （部署期，逐台在线性 + 阻塞原因）。预检只读、与 `deploy` 共享同一套判据，因此"预检说会跳过，部署一定跳过"。

**回归**：M0 21/21、M2 24/24、M3 24/24、M4 31/31、M5 13/13、M6 10/10、M7 12/12、M8 13/13、全量测试 412/412。

### 6.23 M10 对拍基线（M10 各项的验收标尺）

已脚本化为 `scripts/sdui-m10-acceptance.py`。M10 的验收标准——「前端能完成建业务 → 配环节与屏幕 → 加步骤 → 校验 → 部署的闭环」
「校验错误可被结构化修正」——分别落成可观测面：结构化编辑端点（环节/步骤/界面增删改查）、资源抽屉查询、
一键插入转换、镜像生成。编辑是纯平台侧操作，不依赖模拟终端。

```bash
python3 scripts/sdui-m10-acceptance.py --base http://127.0.0.1:18080
# == 18/18 项通过 ==
```

#### 记录一：2026-09-24 —— **18/18 通过**

```
  → 1.      初始定义保存成功
  → 2.      加界面资源成功（版本 + 校验结论一起返回）
  → 3.      加设备触发环节成功
  → 4.      加设备步骤成功
  → 5.      资源抽屉列出界面资源（含初始界面标记）
  → 6.      类型不符被校验报出（type_mismatch + 可插转换 converter）
  → 7.      一键插入转换步骤成功（ai.tts，可删可换）
  → 8.      非法转换动作被拒绝（只允许 ai.stt / ai.tts）
  → 9.      设初始界面成功（peer_main 挪到首位）
  → 10.     初始界面 = peer_main（设初始界面生效）
  → 11.     删步骤成功
  → 12.     删环节成功
  → 13.     删界面资源成功
  → 14.     重复界面 key 被拒绝（不静默覆盖）
  → 15.     单设备镜像返回错误（镜像自动失效 R23）
  → 16.     双设备定义保存成功
  → 17.     双设备镜像生成成功（槽位互换）
== 18/18 项通过 ==
```

#### 关键结论

1. **编辑面是"结构化操作"，不是"整份 JSON 覆盖"**：`BusinessEditorService` 把下标、重复 key、位置这些容易错的东西收进平台侧，
   前端只传"对哪个业务、哪个环节、加什么"。每个操作都改定义 → 落库（新版本）→ 校验，一步拿到"改成了什么样 + 这样改对不对"。
2. **校验结果与编辑同一步返回**（M10.2）：复用 M4 的 `ConfigProblem`（`location`/`expected`/`actual`/`fix`/`converter`），
   前端点一条校验错误就能跳到对应位置，类型不符时 `converter` 字段直接告诉它该插哪一步。
3. **一键插转换（M10.3）只认 R13 的 `text ↔ audio`**：`insertConverter` 只接受 `ai.stt`/`ai.tts`，其余动作拒绝（对拍第 8 项）。
   转换是普通步骤、可删可换；产出名由平台自动生成避免与已有产出撞名。
4. **资源抽屉（M10.4）统一两类资源、带产生位置**：界面（`UiCatalog`，`origin=uis`）与值资源（`ValueTable`，`origin=flows[i].steps[j].produces.x`）
   在同一个端点列出，每条带 R26 要求的产生位置；转换产出标 `transient`（只在本次交互内可见，不进资源区，§5.5）。
5. **保存不生效、部署才生效（M10.5）**：编辑落库 `source=editor` 产生新版本，但只有 M8 部署才下发——D3 的分离由
   `BusinessDefinitionStore`（当前定义 vs 版本快照两张表）保证，编辑器每次保存都不触碰已冻结的部署记录。

**回归**：M0 21/21、M2 24/24、M3 24/24、M4 31/31、M5 13/13、M6 10/10、M7 12/12、M8 13/13、M9 15/15、全量测试 412/412。
