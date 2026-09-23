# 业务构建（工作流 / 业务流）设计主线

> **状态**：**已定稿（2026-09-21）**——业务模型方向由需求方确认（见 §5 决策记录 R1–R12），
> 实施按 §6 实施计划推进。本文是"业务构建**决策与计划**"的唯一落点；
> 业务模型本身的表述（触发器 / UI / 规则）见 [业务模型](BUSINESS_MODEL.md)。
> 相关：[平台重构指南](PLATFORM_REFACTOR.md)、[端云契约](TERMINAL_CONTRACT.md)、[交付台账](DELIVERY_CHECKLIST.md)。
> 素材：[终端接入指南](terminal/README.md)（权威 wire）、[设计提案](proposals/README.md)（未裁决输入）。

## 1. 为什么要单独开这份文档

平台的"业务构建"目前有**三套并存的模型**，分别来自代码、终端 wire、和一份脱离平台的提案，彼此不兼容，
而没有任何文档对这个问题负责：

| | 模型 A：终端本地规则 | 模型 B：平台节点工作流 | 模型 C：提案的线性业务流 |
| --- | --- | --- | --- |
| 出处 | [终端接入指南](terminal/README.md) §5、[模拟脚本](terminal/lcd085_platform_simulator.py) | 代码 `sdui/workflow/`、`sdui/v2/business/` | [proposals/business-flow](proposals/business-flow/README.md) |
| 形态 | 静态绑定表：`scenes[≤8] → bindings[≤16] → responses[1..4]` | 节点图：`nodes + edges(from,to) + slots`，拓扑排序成线性计划 | 线性：`源 → 转换器 → 页面 → 行为` |
| 值传递 | **无**。响应参数必须全静态 | 节点间 `$ref` + `NodeTypeRegistry` 类型 + 平台产物（artifact） | `@引用`，仅 invocation 作用域 |
| 平台续接 | 终端本地跑完响应序列 → `platform.interaction.report(token)` | `platformSteps` 固化在部署记录，token 的 `contextRef` 恢复上下文 | `automation.steps` 顺序执行 + `present` 落地 |
| 能力目录 | 终端 `CapabilitySchemaV2`（actions / triggers / `usableIn`） | `NodeTypeRegistry`（Java 硬编码）+ `CapabilityNodeCatalog` | 能力契约（`role`/`in`/`out`/`version`/`errors`） |
| 页面组织 | 主视图三类互斥，随 `scene_id` 原子激活 | `uiTemplates` + slots + `PrimaryViewPublisher` | `pages` + `transitions` + 四类 `present` 目标 |
| 外部能力 | 平台自行决定 | 平台内已有 TTS/STT、DrawThings | 平台**不**实现 AI，全走外部 provider HTTP 契约 |

**关键判断**：模型 A 是终端已交付的事实，不可协商；模型 B 是当前代码的实际形态；模型 C 是设计意图的完整表达，
但从未与 A、B 对齐。业务构建要讨论的不是"选哪一个"，而是**用哪套平台内模型去编译出 A，并明确 B/C 各自保留什么**。

## 2. 当前实现事实（代码取证）

### 2.1 设备侧配置（`sdui/v2/business/`）

- `BusinessConfig{deviceId, configVersion, triggers[]}`，wire 为 `business.update{configVersion, triggers[{triggerId, source, token?, responses[{action, params?}]}]}`。
- `TriggerSource` 只有 `PHYSICAL`（`button.`）与 `PLATFORM`（`platform.trigger`）。
- `ResponseStep{action, params}` 刻意无控制流字段；`TriggerBinding.contextRef` 不下发，只用于平台恢复上下文。
- **与终端 v2 指南不一致**：指南是 `business.scenes.replace{scenes[]}`，代码是 `business.update{triggers[]}`；
  `display.section` vs `display.section.set`；`capability.get` vs `device.schema.get`/`device.schemas.ready`/`device.ready` 协商流程。
  代码里没有 `scenes`、没有双 Schema 分片、没有 `device.ready`。详见 [端云契约](TERMINAL_CONTRACT.md) 与 [交付台账](DELIVERY_CHECKLIST.md)。

### 2.2 平台编排（`sdui/workflow/`，约 3100 行）

- `NodeWorkflowDefinition{slots, nodes{nodeId,slotId,nodeType,params}, edges(from,to), uiTemplates}`；
  `NodeWorkflowEdge` **无条件字段**，边只表达先后，运行时 `NodeWorkflowSupport.executionPlan` 拓扑排序成线性计划 → 实际是"带图形编辑器的线性流程"。
- `NodeWorkflowParameterResolver` 解析 `{"$ref": nodeId}`，类型来自 `NodeTypeRegistry`（Java 内 `Map` 硬编码，如 `audio/recording`、`button/state`）。
- `WorkflowBusinessConfigAssembler` 部署时按 slot 下沉静态前缀，遇第一个不可下沉节点截断；`platformSteps` 落进 `NodeWorkflowDeploymentEntity.businessConfigs` 固化。
- `platform.interaction` → token → `contextRef = wf:<workflowId>:<triggerNodeId>` → `WorkflowPlatformStepExecutor` 续接。
- "不可下沉"判据：动作名与参数是否静态、是否依赖平台产物（不因终端能否读自身状态而改变）。

## 3. 需要一起裁决的设计问题

每条都需要一个结论；倾向列只是我的初判，供讨论时反驳。

| ID | 问题 | 影响面 | 倾向 | 状态 |
| --- | --- | --- | --- | --- |
| D1 | 平台内编排模型用哪一个：保留节点图（B）、改为线性业务流（C）、或二者合一？ | 编辑器、存储、编译、运行时全部 | 采用**有序 `bindings` 数组 + 保留 `slots`**，去掉 `edges` 与图校验（节点图不再是存储形态） | **已确认**（2026-09-21，R1） |
| D2 | 平台内值传递模型：保留 `$ref` + 类型系统（B），还是改为"槽位契约 + 转换器"（C）？ | 参数解析、类型目录、编辑器校验 | 显式命名引用值而非节点；契约不匹配编译报错 | **已确认**：`@name` + `text/number/series/image/audio` 五种契约 + 编译期报错，转换器由作者显式插入，不静默自动插 |
| D3 | 一次终端交互回流平台后，平台侧的"待执行计划"是部署期固化（B）还是按当前定义实时求值（C）？ | 漂移与可观测性 | 维持部署期固化——设备已按旧配置运行，实时求值必然漂移 | **已确认**：部署即冻结 `(businessId, version, 设备配置, 平台计划)`；平台步骤只读部署记录；token 由 `(deploymentId, bindingIndex)` 派生，重部署即作废旧 token |
| D4 | 能力/节点目录的**单一来源**是谁：终端 `CapabilitySchemaV2`、`NodeTypeRegistry`、`CapabilityNodeCatalog`、还是能力契约？ | 编辑器可用项、下发前校验、文档 | 终端 Schema 为唯一事实，平台目录只能是它的投影，不能反向要求终端 | **已确认**（2026-09-21，R2） |
| D5 | 平台内 AI（TTS/STT、DrawThings）保留，还是按提案改为纯外部 provider？ | `ai/`、`sdui/service/audio/`、编排步骤 | `ai.*` 一律走外部 provider；`device.*`、`source.timer` 为平台内置能力，与外部 provider 同契约 | **已确认**（2026-09-21，R3） |
| D6 | 动态节点（跨设备、依赖平台产物）如何表达与续接？ | token、跨设备边界 | 保留 slots 并支持**跨设备步骤**；平台侧不可下发的动作（`rgb.effect`/`audio.record` 类）在**编译期显式拒绝**，不自造绑定 | **已确认**（2026-09-21，R5/R6） |
| D7 | 场景/页面：`scene_id` 与主视图如何组织？终端的 ≤8 scene / ≤16 binding / 1–4 response 硬限怎么在编辑期暴露？ | 主视图下发、菜单冲突校验、编辑器约束 | 编译目标已定（§4）：编译期硬校验额度与菜单冲突 | **已确认**（2026-09-21，R11/R12 随之关闭，见 §4.1） |
| D8 | Agent 接入（MCP 编辑工具 + 本地桥 + 触发器注册）是否在当前范围？ | 新模块、鉴权、契约面 | 本期不做，先冻结模型；编辑 API 仍按可被 MCP 适配的形态设计 | **已确认**（2026-09-21，R10） |

### 3.1 候选模型草案（D1 未裁决，仅供后续讨论）

下面是 2026-09-21 讨论中给出的形态草案，**尚未采纳**。D2、D3 的结论已体现在其中，可作为讨论起点：

```jsonc
BusinessFlow {
  id, version, name,
  slots:   [ { slotId, name } ],                        // 设计期占位，部署期映射真实设备（来自 B）
  bindings: [
    { trigger: { triggerId, slotId, source },            // source: device | external | schedule
      steps:   [ { nodeId, type, params } ],             // 数组顺序即执行顺序；无 edges
      present: [ { to: view|image|canvas|audio, ... } ], // 可选，缺省保持当前视图
      onError: [ ... ] }
  ]
}
```

它与终端的 `binding` 概念 1:1，编译关系可逐条核对：

- 一个 `binding` 的触发若来自设备，且其 `steps` 静态前缀可下沉，就编译成终端的一条 `binding`；
  首个不可下沉步骤（参数含 `@` 或依赖平台产物）处截断，尾部补 `platform.interaction.report(token)`。
- `present` 编译成主视图消息（`display.section.set` 等），需要随视图切换规则时携带 `scene_id`。
- 外部触发与定时触发没有设备侧产物，直接执行平台步骤序列。

未定部分：`edges` 是否保留、`present` 是否独立于 `steps`、多触发与多页面在模型里如何组织（见 §4.1）。

## 4. 编译目标（已裁决）

2026-09-21 已确认终端 v2 指南与模拟脚本为权威输入，业务构建的编译目标固定为：

- 业务配置：`business.scenes.replace{scenes[]}`（scene ≤8 / binding ≤16 / responses 1–4），**不再有 `business.update`**。
- 主视图：`display.section.set` / `display.image.begin` / `display.canvas.open`，可携带 `scene_id`；携带时视图与该 scene 原子激活。
- 平台续接：`platform.interaction`（无 `id`）+ `platform.interaction.report{token}`。
- 能力协商：`device.hello`（双 hash）→ `device.schema.get` → 分片 → `device.schemas.ready` → `device.ready`。

### 4.1 scene 的全局性、额度与按键语义（2026-09-21 已关闭）

终端把 scene 定义为"设备上的一组 `trigger → responses`"，与页面唯一的联系是下发主视图时携带的 `scene_id`。
本节曾据此推出"同一台设备上同一个 trigger 只能有一种语义"，并给出 P1/P2/P3 三种处置。**该推论已被推翻**：
规则组与 UI 是成对切换的，只要每个 UI 各有自己的规则组，按键语义就能按 UI 区分，不存在冲突。
结论见 [业务模型](BUSINESS_MODEL.md)；本节保留的是仍然成立的两条约束：

- scene 数量上限 ≤8 是**整台设备**的额度，不是每个业务或每个页面的额度；额度由终端定义，平台校验并按设备记账。
- `menu_section` 原生占用 `button.plus.short_press`（切换选项）与 `button.pwr.short_press`（确认），
  菜单页的 scene 不得再绑定这两个 trigger；**该冲突会导致整份规则下发失败，必须在平台侧预检**。

历史处置方案（P1 全局统一 / P2 平台决策 / P3 混合）**不再需要**，保留在 [业务模型](BUSINESS_MODEL.md) §12 的否定清单中备查。

## 5. 决策记录

| 日期 | ID | 结论 | 影响 |
| --- | --- | --- | --- |
| 2026-09-21 | 编译目标 | 采用终端 v2 方案：`business.scenes.replace` + 双 Schema 协商（即 [端云契约](TERMINAL_CONTRACT.md) C1–C3 裁决） | 业务构建的 wire 目标固定；scene 全局性与额度约束见 §4.1 |
| 2026-09-21 | D2 | 值传递用 `@name` 引用值（不是节点），契约 `text/number/series/image/audio`，不匹配即编译报错；转换器由作者显式插入 | 现 `{"$ref": nodeId}` + `extractPath` 机制待替换；类型目录归属仍待 D4 |
| 2026-09-21 | D3 | 部署即冻结 `(businessId, version, 设备配置, 平台计划)`；平台步骤只读部署记录；token 由 `(deploymentId, bindingIndex)` 派生，重部署作废旧 token | 现有无失效语义的 `contextRef` 待改造；编辑不自动生效 |
| 2026-09-21 | R1 | 编排模型存储为**有序 `bindings` 数组 + `slots`**；`edges` 与图校验从模型移除（图只是视图） | `NodeWorkflowDefinition` 换模型；编译器按数组顺序产出终端绑定 |
| 2026-09-21 | R2 | 能力目录**以终端 `CapabilitySchemaV2` 为唯一事实**，平台目录是它的投影 | `NodeTypeRegistry` 硬编码类型与 `PRESENTATIONS` 退化为展示/补充，不得反向要求终端 |
| 2026-09-21 | R3 | 能力来源**分三层**：终端原生上报 → **平台自带实现**（先做 STT / TTS 这类音频服务）→ 外部服务；三者共用同一份契约，且**来源不进配置**（外部服务是自带实现的替换项） | 平台内 TTS/STT **保留为默认实现**，不强制外移；provider 调用层作为可替换项进入本期 |
| 2026-09-21 | R4 | 开放**外部触发器**：注册表 + 入站端点 + 幂等键；调度/重试/更新由注册方负责。**业务自身带来的云端调用（云端调用步骤）走同一机制**，不另立一套 | 新增入站 API 与作用域鉴权；需要一个"由业务发起"的调用形态 |
| 2026-09-21 | R5 | 平台侧不可下发的动作（`rgb.effect`/`audio.record` 类，`usableIn=binding`）在**编译期显式拒绝** | 需要独立编译错误码；这类链路本期不闭环（缺口 G25 以"不静默"处置） |
| 2026-09-21 | R6 | 本期**支持跨设备步骤**，保留 `slots` 作为设备角色 | token 需能表达"哪台设备续接 + await 点"；并发准入按目标设备 |
| 2026-09-21 | R7 | 作用域本期只有 `invocation`；`session` 遇上报"不支持" | 多轮上下文由外部能力用会话键自行维护 |
| 2026-09-21 | R8 | 并发与重入：**单设备单流程**，进行中收到的新事件丢弃并记录；重复触发器按幂等键去重 | 运行时需要设备级准入层；跨设备步骤需按目标设备加锁 |
| 2026-09-21 | R9 | 持久化边界：业务定义、部署记录、运行记录、token、主视图快照**全部落库** | 回收 L1（内存实现）与 L7（主视图快照仅内存） |
| 2026-09-21 | R10 | Agent 接入（MCP 编辑工具 + 本地桥）**本期不做** | 编辑 API 按可被 MCP 适配的形态设计，不引入 Agent 专用结构 |
| 2026-09-21 | R11 | **已关闭**：规则与 UI 成对切换且互相隔离，按键语义天然按 UI 区分，无需 P1/P2/P3 的全局取舍；录音、灯效这类本地即时动作由所属 UI 的规则声明 | §4.1 的按键冲突问题不再存在，也不需要"全局固定语义"的约定 |
| 2026-09-21 | R12 | **已关闭**：规则组与 UI 一一对应；设备级额度由终端定义，平台在部署与下发前校验并按设备记账 | 不再新增业务级资源规则，额度分配不构成模型议题 |

| 2026-09-21 | R13 | 类型不符由**编辑器在配置期插入一步转换**（`ai.stt` / `ai.tts`）：转换是普通步骤，且**不选目标**；产出的值只在本次交互内使用、不进资源区 | 本期只支持 `text ↔ audio`，其余类型不符编译报错；D2"转换器由作者插入"不变，编辑器只是代按一次 |
| 2026-09-21 | R14 | **续接由平台隐含**：用户配置的单位是**【触发器 → 执行】**，可以无限往下配；执行没做完时平台包**一次上报 + 一个隐藏触发器**（`platform.callback`），**用户看不见、不维护、不限次数**，**算同一次业务流程且留在当前环节**（上下文保留） | **不新增节点/业务概念**；需要续接的编译规则，以及"之后的设备侧执行靠运行期进入入口" |
| 2026-09-21 | R16 | **装上成功 = 显示这个业务的第一个界面**（初始界面）并激活规则；**没装业务/卸下后显示平台的设备默认页**（终端状态，与业务无关） | 需要一张与业务无关的默认页；部署动作的"成功"以界面已生效为准 |
| 2026-09-21 | R17 | **设备离线不下发**，部署明确失败并提示，**不排队**；在线但被拒同样算失败（定位靠平台侧校验）；掉线重连按当前部署重新投影 | 部署结果必须可观测；需要按设备记录部署状态 |
| 2026-09-21 | R20 | 平台侧**不做"控制区"**（选目标 + 发起），选目标只有"外部调用时指定"或"部署时固定"两条路；**一次发起跑完整业务**，不支持从中间某段开始 | 应用页不需要控制界面；对外接口承担发起职责 |
| 2026-09-21 | R19 | 多业务同装一台设备时**"谁最近被触发，屏幕就归谁"**（装上算一次生效）；离线部署失败挂"未生效（设备离线）"、**上线后手动重试**；批量部署**逐台记状态、不回滚**；执行记录只留最近 N 条 / N 天 | 需要"当前生效者"的运行期状态；部署状态必须按设备记录 |
| 2026-09-21 | R18 | **只维护一张简单的执行记录表**（谁触发、哪台设备、哪个环节、成功/失败、停在哪一步、时间），不做回放与调试记录 | 新增最小审计表；P5 的"完整回放"降级 |
| 2026-09-21 | R15 | **每一段都要声明"屏幕是什么"**（沿用当前界面 / 切到某界面 / 新建），因为**规则组不能单独激活、必须随一次视图下发**；**UI 不是可选项**，也不必每段新建；**纯平台段可以没有界面** | 界面不再"一段一个"；编译期要按段产出视图下发 + 规则组；沿用当前界面时是"重推同一界面 + 换规则组" |

### 5.1 能力边界口径（R3 的落地前提）

- **能力契约**只覆盖"有输入输出的处理步骤"：源（`source.*`）、转换器（`ai.*` 等）、执行器（`device.*`）。
- **不是 provider 能力**：主视图下发（`display.*`）、音频下行（`audio.*`）、`platform.interaction.report` 的编译、
  token 管理。这些是平台与终端的内建出口，本地实现，不走 provider 传输层。
- **判据（2026-09-21 已确认）**：用户配的是"平台能做的事"，**不配"由谁提供"**；来源只影响平台内部怎么实现，
  不影响配置、校验与错误提示。平台自带实现的动作**开箱可用**，外部服务是可替换项。

## 6. 实施计划（2026-09-21 定稿）

> 目标：完成业务构建的**完整功能开发与落地**，再做功能微调。任务状态在
> [交付台账](DELIVERY_CHECKLIST.md) 回填；本表只固定范围、顺序与依赖。
> 阶段内任务按顺序执行；同一阶段内可并行的任务不额外标注。

| 阶段 | 任务 | 产出 | 验收 | 依赖 |
| --- | --- | --- | --- | --- |
| **P0 契约对齐（按 v2 改造）** | 确认 §5.1 能力边界口径 | 口径说明 | **已确认（2026-09-21）**：三层来源，来源不进配置 | — |
| | 按已裁决的 v2 契约改造代码：业务配置、主视图名、Binary 帧头、能力协商（清单见 [端云契约](TERMINAL_CONTRACT.md) §7） | 代码与契约一致 | 与 `terminal/lcd085_platform_simulator.py` 逐条对拍通过 | — |
| | 把模拟脚本接成契约测试输入 | 契约测试骨架 | 脚本可直接作回归基线 | — |
| **P1 模型与存储** | `BusinessFlow` 模型：`slots` + 有序 `bindings`（`trigger`/`steps`/`present`/`onError`）；执行没做完时由平台隐含续接（R14） | 模型类 | 能表达跨设备绑定、有序步骤与多段衔接 | P0 |
| | 校验器 | 校验结果（机器可读） | 引用可解析、契约可满足、scene 额度、trigger 全局唯一、菜单冲突五类错误可复现 | P1.1 |
| | 落库：定义 / 部署 / 运行 / token / 主视图快照 | JPA 实体与迁移 | 平台重启后配置、token、当前视图可恢复 | R9 |
| | 旧 `NodeWorkflowDefinition` 迁移 | 迁移或兼容读取 | 既有定义可读入新模型 | P1.1 |
| **P2 能力与契约** | 能力契约模型（`role`/`version`/`in`/`out`/`timeout_ms`/`errors`/`idempotent`，五种契约类型） | 契约模型与注册表 | 契约可注册、可校验、可查版本 | P0 |
| | 能力目录 = 终端 Schema 投影 + 平台内置登记 | 目录服务 | 目录项与设备能力一致，不存在"能配不能跑" | R2 |
| | provider 调用层：注册表 + HTTP 信封 + 超时 + 错误映射 + 幂等重试 | provider 调用层 | provider 可插拔替换；超时与失败有明确错误码 | R3 |
| | 平台自带的 STT / TTS 接入统一能力契约（作为**默认实现**） | 默认实现 | 不接任何外部服务也能跑通"录音 → 转写 → 显示" | R3 |
| **P3 编译器** | 模型 → 设备级 `scenes`/`bindings` | 编译器 | 单设备配置可下发并被终端接受 | P1、P2 |
| | 下沉判定（静态前缀截断、跨 slot 不阻断）+ `@name` 解析 + 续接编译（`platform.callback` → 设备侧上报） | 组装器改造 | 每个未下沉步骤可回答"为什么不下沉"；多次续接按顺序接上同一次业务流程 | P1 |
| | 编译期契约校验 + R5 类动作显式拒绝 | 编译错误码集合 | 编译错误机器可读且可定位 | R5 |
| | `present` → `display.*`（携带 `scene_id` 原子激活） | 主视图编译 | 视图与规则组同步生效 | P3.1 |
| | 设备级 scene 分配与额度校验 | 分配器 | 超额度在编译期失败，不顶掉其他部署 | R12 |
| | 类型不符检测 + 转换步骤插入（`text ↔ audio`，其余报错） | 校验/编辑接口 | 编辑器能提示并插入，编译期能拦住其余类型组合 | R13 |
| **P4 运行时** | token → `(deploymentId, bindingIndex)` → 冻结计划 | token 与续接改造 | 重部署后旧 token 失效 | D3 |
| | 线性步骤执行 + `invocation` 作用域 + 超时中止 + `onError` | 执行器 | 任一步失败即中止，不自动重试（非幂等） | P3 |
| | 设备级准入：单流程、丢弃在途、幂等去重 | 准入层 | 连按与重复投递不产生重复渲染 | R8 |
| | 跨设备步骤：目标 slot、并发、断线语义 | 跨设备执行 | 两设备流程互不阻塞，A→B→A 不死锁 | R6 |
| | 平台步骤移出连接线程（含租户上下文传递） | 异步执行器 | 连接线程不被 TTS/音频下行占用 | L6/Q8 |
| | 外部触发器入站：注册表 + 端点 + 幂等 + 作用域鉴权 | 入站 API | 幂等键重复不产生重复渲染 | R4 |
| **P5 可观测** | 一张**简单的执行记录表**（谁触发、哪台设备、哪个环节、成功/失败、停在哪一步、时间） | 审计表 | 出问题能查到是哪一次、停在哪一步（**不做回放**） | P4 |
| | inspect / conflicts / 额度接口扩展 | 运维 API | 部署前可给出阻塞提示 | P3 |
| | 重连重投影当前视图与规则组 | 恢复逻辑 | 重连后视图与配置一致 | P3 |
| **P6 收尾验收** | 旧协议路径剪除 | 删除清单 | 引用图复核通过 | 真机切换 |
| | 模拟设备全链路回归 + 真机验收矩阵 | 验收报告 | 《交付台账》逐项转 `已验收` | 全部 |

**关键路径**：P0 → P1 → P2 → P3 → P4。P5 可与 P3/P4 并行；P6 卡在真机切换。

**已知阻塞**：只剩 **M3**（生产设备认证）与**真机验收为零**，都不阻塞开发；
`rgb.effect`/`audio.record` 类平台步骤按 R5 不闭环。
C4 已裁决（终端不支持 `audio.abort`，平台移除依赖、以断流超时收敛），M2 已提供（结构见[端云契约](TERMINAL_CONTRACT.md) §2.5）。

**校验归属**：终端的 `invalid_config` 是**没有字段细节的单一错误码**，因此平台必须在下发前完成**全量本地校验**；
终端错误码只作兜底信号、不用于定位。这也意味着"AI 通过结构化错误自愈"必须建立在平台侧校验之上。

**本期范围外**：Agent 接入（MCP 编辑工具 + 本地桥，R10）、`session` 多轮作用域（R7）、
通用工作流引擎 / DAG / 并行分支（非目标）、平台内**其它** AI 实现（R3 只保留 STT / TTS 作为自带默认实现）、
转换只做 `text ↔ audio`（R13）、群组（应用）层与临时占用主屏（方向见 [业务模型](BUSINESS_MODEL.md) §11）。

**已无待裁决项**：原 R11（按键语义处置）与 R12（scene 额度分配）随 [业务模型](BUSINESS_MODEL.md) 定稿关闭；
R3 的能力边界口径也已确认（§5.1），见 §5 决策记录。
