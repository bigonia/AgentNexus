# AgentNexus 项目长期记录

## 文档约定

- `docs/` 是权威来源；设计/实现变更必须同步更新对应 Markdown。
- LCD_085 活跃文档固定 **6 份**，均在 `docs/sdui/`：`README.md`、`PLATFORM_REFACTOR.md`、`TERMINAL_CONTRACT.md`（C1–C4 已裁决，仅 **M3 生产认证**开放）、`BUSINESS_MODEL.md`、`BUSINESS_BUILDING.md`（**决策 §5 + 计划 §6 M0–M11 + 开发方式 §7**）、`DELIVERY_CHECKLIST.md`（**§6 模块进度表**、§6.13 对拍基线）。新内容归入现有职责，不新增平行文档。
- `docs/sdui/terminal/` 是**终端权威素材**（只读）；`proposals/` 是**未裁决设计输入**（可矛盾，不得当事实引用）；`archive/` 冻结历史。旧路径 `lcd085-refactor/*`、`terminal/TERMINAL_CONFIRMATIONS.md`、`front/CLIENT_API.md` **已归档**，引用即引用历史。
- 设计未定义但必须实现的标 `// TODO(lcd085-refactor):`；登记位置：契约项 → `TERMINAL_CONTRACT.md`，业务构建项 → `BUSINESS_BUILDING.md`，进度与缺口 → `DELIVERY_CHECKLIST.md`。
- 待确认项按**耦合**分批确认（同批任一项不一致整批无法联调），最小可联通集是连接层（握手 / hash / 帧头 / 错误名）。"平台假设待核对"vs"缺输入"：平台已有取值 → 待核对；平台未实现 → 缺输入，需终端给定义，不能问成"你们是不是也这样"。
- 体系整理：09-21（`platform/`→`terminal/`、`业务流程/`→`proposals/business-flow/`）；09-23（计划改为**按功能模块 M0–M11**，新增《业务构建》§7、《交付台账》§6）。

## 开发方式（`BUSINESS_BUILDING.md` §7）

- 单位是**工作项**（模块下可独立验证的最小增量），一项验证通过才开下一项。
- 验证分层：**L3 端到端联调（首选）> L2 外部调用 > L1 编译 > L0 单测**。用户明确**不要过多单测**，**单测不作门禁**；只有逻辑无法外部观测（hash、二进制编解码、校验器分支）才补聚焦测试。既有测试必须保持可运行。
- 状态回填必须附**可重放**证据（命令 + 期望输出，或落库 / 日志位置）。审计 = 抽查工作项重放证据，抽样不过则整模块回退 `部分实现`。
- **接口权限开发期放行**：`SecurityConfig` 已 `permitAll` 掉 `/api/**`、`/ws/**`；禁止为测试改 `JwtRequestFilter` / `JwtUtil`。
- **前端不在本仓库**：UI 能力以"能被外部调用"的 HTTP 接口为交付形态；`static/*.html` 不是交付物，不投入美化。
- 每个工作项开工前过 §7.5 五问（有模型依据？踩旧概念？超范围？动旧路径？证据怎么产生？）。
- 起服务**必须显式钉端口** `--server.port=18080`（不指定会随机绑定），并加 `--spring.ai.mcp.client.enabled=false` 跳过 MCP（playwright `cmd /c npx` 在 macOS 上拖慢启动）。命令见台账 §6.13。
- 终端模拟器**必须加 `-u`**（否则被 `timeout` 杀掉丢缓冲）。`/tmp` 日志用 Grep 工具查（bash 里 grep 被沙箱拦）。
- 工具 shell 会回收脚本派生的后台进程：起平台用 Bash 工具 `run_in_background=true` 直跑 `./mvnw spring-boot:run`，不要 `nohup` 包脚本。

## 代码约定

- 重构期"**新通道并行、旧路径不动**"：新代码放独立包（如 `sdui/v2/`），旧实现原样保留，收尾一次性剪除。
- 协议常量集中在 `V2Names` / `ProtocolErrors`；可配置上限与超时集中到 `@ConfigurationProperties` 并在 `application.yml` 写默认值。
- 平台侧不镜像终端微观执行状态（只保留业务态与连接态）。
- 终端本地响应序列的动作**必须全静态**（无 `$ref`、不依赖平台产物）；业务动态由平台为同一动作签发不同 token。下沉判据只有一条：动作名与参数是否静态、是否依赖平台产物 —— **不看终端是否需读自身状态**。
- 「部署成功」必须等价于「配置能被终端接受」：落库前完成组装校验并跑一次下发校验器干跑（`BusinessConfigService.validate`），不复制校验规则。
- 平台步骤在**部署时固化**进 `NodeWorkflowDeploymentEntity.businessConfigs`（D3「部署即冻结」），运行时读部署记录而非按当前定义重组，否则定义被编辑后与设备侧已生效配置漂移。
- 不可平台请求的动作（Schema `usableIn` 只含 `binding`）返回 `terminal_action_required` 且 `ok=true`，不退化成旧协议遥控路径。
- 业务 UI 唯一下发出口 `PrimaryViewPublisher`；单 Section 收敛只在 `SectionViewResolver`。v2 无 Section 级增量更新，Patch 必须在平台侧合成完整 Section。
- **Section 类型门禁只认一处**：v2 `CapabilitySchemaV2.surface.ui.sectionTypes`（经 `CapabilityQueryService.sectionTypes`）。模板创建的**类型存在性**由 `SectionTypeCatalog.isValidType` 校验，下发门禁不再与平台类型目录求交。
- `SectionTypeCatalog` 来源是 `EventCatalogLoader`（YAML 边界），**不是** `EventRegistry`；被 `ui` 与 `v2`（经 `SectionDataCodec`）共同依赖。
- **v2 的 WebSocket 线程没有租户**：`sdui_device` 是全局表（`ownerUserId` 列），部署/运行/UI 上下文才是租户表。设备线程读写租户表必须经 `DeviceTenantContext`。**mock 测试不落库，这类缺陷不会暴露。**
- **不做灰度，v2 是唯一协议**：不设计按设备分流的开关或双写路径。旧协议存废只取决于终端固件切换进度。
- 待删旧实现标 `@Deprecated(since="0.10.0")` + 替代项注释并登记 `12_DESIGN_NOTES.md` §7。但**批量标注有假阳性**（`SectionPatch` 被 v2 主视图收敛依赖、`SectionTypeCatalog` 被 `SduiUiTemplateService` 依赖）：照 `@Deprecated` 删会编译通过、测试全绿、功能悄悄消失。以引用图逐个核对。
- 旧协议栈通过 `List<TopicHandler>` / `List<BinaryFrameHandler>` 由 Spring 收集装配，整块存活；"零引用"判断 SDUI 死代码会误判。
- **可删判据三条，缺一不可**：①所有引用者也都可删；②没有实现"删除集之外的工程内契约"（Spring 按类型注入的实现类天然零显式引用者）；③**不是接线根**（`@Configuration` / 实现框架回调接口的类 —— 删除后果不体现在引用图上）。
- 工具 `scripts/sdui-refgraph/refgraph.py`；解析注意 `import a.b.*;` 通配。三个口径：**"引用数"≠"释放量"**（须把 X 视为已删重跑收敛）；**保留闭包**（从保留包求可达集，种子排除接线根与 `controller`/`debug` 待裁层）；**阻塞源归因**（给"拖住它的保留层入口"，不是"谁引用了它"——多数滞留类陷在旧簇内部循环，循环不构成保护，用"引用数"排序会得出相反结论）。**用闭包找"唯一入口"，别急着重构整个包。**
- 节点目录真值在 `NodeTypeRegistry`（编辑器与运行时共用），新增节点类型必须同步更新 `WorkflowActionMapper` 映射。
- 跨包依赖：`business` → `capability`，反向禁止。`WorkflowActionMapper` 已拆 `name()`（命名与参数规整）+ `verify()`（下沉门禁），迁移器只调 `name()`。
- `Map.copyOf` 不接受 null；"契约名写错"必须保留为 null 让校验层报出来（用 `ModelCollections`）。

## 对外接口集

- 四条单一来源约束：在线态 = `DeviceConnectionRegistry`；能力 = v2 `CapabilitySchemaV2`（经 `CapabilityQueryService`）；校验器 = `BusinessConfigValidator`；出站路径 = `PlatformRequestService`（经 `PlatformRequestDispatcher`）。出现第二份来源即回归。
- 路径一律用 v2 词汇（`actions` / `triggers` / `view` / `requests` / `bindings`），**不复用旧词**（`commands` / `sections`）。
- 接口取舍判据只有一条：**它在闭环某一步上是否承担不可替代的职责**（上线 → 能力核验 → 编排 → 部署 → 终端本地执行 → 交互上报 → 平台续接 → 观测）。
- `usableIn` 是前端必须尊重的分界线：只声明 `binding` 的动作平台发不出请求，接口如实返回 `unsupported`。
- "端点是否仍被前端使用"不要靠印象：`scripts/sdui-front-paths.py` 扫 `static/*.html`。扫描器**只能看见字面量路径**，`api(devicePath('/requests'))` 式拼接会**静默漏报**；带参数路径曾因正则在右括号即止被截断成半截（0.14.3 修正）。
- `/board-types/{board}/section-triggers` 的"旧模型泄漏"定性**已撤销（0.14.1）**：输入是平台页面定义与 Section 类型目录，与终端固件无关；`UiSpec` 只有类型名名单，派生三级树不成立。不阻塞 P5c。

## 构建

- 本机 Maven 需绕过 Git Bash 的 `MAVEN_HOME` 反斜杠问题，且每次编译前清 `target/maven-status`。该目录文件数会触发批量删除保护，`rm` 被拒后 `&&` 链短路成"构建 1 秒结束"的假象 —— 用 `mv` 改名代替。详见用户级 skill `agentnexus-build-verify`。
- 全量测试基线 **412 项通过**（0.14.2 记录的 356 已过期，M0–M2 新增聚焦测试后为 412）。
  `DbCrawlerV4ApplicationTests`（唯一 `@SpringBootTest`）依赖外部 MCP 可达，偶发 `McpClientAutoConfiguration` 20s 超时导致失败而**与代码无关**（`Caused by` 落在 `mcpSyncClients`），重跑即可。

## 待办主线

> 各模块的完整证据与缺陷记录在 `DELIVERY_CHECKLIST.md` §6.0–§6.18 与每日日志；此处只留**当前状态 + 跨模块不变量**。

- **M0–M10 全部已完成**（`已实现`），对拍基线：M0 **21/21**（§6.13）、M1 **before 12/12 + after 11/11**（§6.14）、M2 **24/24**（§6.15）、M3 **24/24**（§6.16）、M4 **31/31**（§6.17）、M5 **13/13**（§6.18）、M6 **10/10**（§6.19）、M7 **12/12**（§6.20）、M8 **13/13**（§6.21）、M9 **15/15**（§6.22）、M10 **18/18**（§6.23）。全量测试 **412/412**。
  - 关键落地（跨模块要记住的）：`DeviceTaskExecutor`（按 `deviceId.hashCode()` 散列的单线程跑道 + 有界队列 `AbortPolicy`）；7 张表（定义/版本/部署/运行/token/主视图快照/能力快照）；环节模型 + `@引用名`；对外凭据第三 token 方向 `EXTERNAL`（`xc_`）；`contextRef` 统一 `biz:<businessId>:<flowKey>`；下沉判定（平台步骤截断 / 跨设备留平台不截断 / `ui.show` 留平台 / `@引用` 留平台 / `usableIn` 不含 `binding` → `action_not_sinkable`）。
  - M0 对拍暴露 5 个"编译通过、单测全绿、真机必挂"型缺陷（线程/租户身份问题，§6.13），共性：**"谁在哪个线程、以哪个身份执行"**——单测不落库不换线程，端到端对拍前发现不了。

- **M6 运行时执行 —— 已完成**（依赖 M5，已解除）。
  - 落地：`orchestration/runtime/FlowRuntimeService`（监听 `BusinessInteraction`，认 `biz:` 前缀 contextRef，`resolveReport` 反查 token → `activeOfDevice` 找部署 → 读冻结计划 `platformStepsOf` → 线性执行 + `InvocationScope` 值作用域 + 失败即中止 R27 + 自激检测 R24）+ `FlowInvocationGuard`（自激/回环，内存态按 invocationId 追踪）+ `PlatformStepExecutor`（新模型平台步骤：`ai.tts`→TTS 产 PCM 写作用域、`ai.stt`→STT 产文本写作用域、`ui.show`→渲染界面 + `display.section.set` 带 `scene_id`、`audio.play`→`audio.start→PCM→audio.stop`、`platform.callback` 跳过）。
  - **首环节步骤必须编 platformSteps**：`SceneCompiler.compileInitialFlow`（首环节无终端触发器，全部由平台执行）；否则 M6 激活首环节时冻结计划里取不到步骤。`sceneIdOf` 改 public 供 M6 算 `ui.show` 的 `scene_id`。
  - **冻结计划固化 `uis`**（`ScenePlanCodec.toMap(result, definition.uis())` + `uisOf` 反向还原）：D3 要求运行时只读冻结计划，界面资源必须跟冻结一起固化，否则设备按旧配置跑时界面定义已被编辑器改掉。
  - **`ScenePlanCodec.stepToMap` 的 action 序列化**：PLATFORM 形态 `CompileStep.action()` 为 null，必须回落 `step.step().action()`，否则反序列化 `FlowStep` 构造抛「步骤动作名不能为空」。
  - **R8/M6.5 独占资源串行化不需要叠准入层**：音频通道/主屏/规则组的互斥已由 `AudioStreamService`（`audio_busy`）/`DisplaySessionService`（三视图互斥）分别保证，同设备步骤串行由 `DeviceTaskExecutor` 单线程跑道保证；再叠一层会形成第二处真值。
  - **M6 完整闭环依赖 M8**：上报 token 的 `deploymentId`/`flowKey` 签发时是 null（M8 下发时才填），M6 对拍用调试端点 `POST /api/v1/sdui/debug/business-interactions/continue`（`{deploymentId, deviceId, flowKey}`）直接驱动 `continueFlow`（L2）。`ai.stt` 值流仍依赖 `AUDIO_UPLINK` 消费链（P2 TODO）。
  - 下一步 **M7 能力与契约**（依赖 M0/M1，M7.6 能力快照已落地）或 **M8 部署与应用**（依赖 M5/M6，是 M6 完整闭环的上游）。

- **M7 能力与契约 —— 已完成**（依赖 M0/M1，已解除）。
  - 落地：`orchestration/contract/ActionContract`（契约模型：role/version/in/out/timeoutMs/errors/idempotent，值用 `ValueType` 五种）+ `ContractSource`（三层 `TERMINAL`/`PLATFORM`/`EXTERNAL`）+ `ContractEntry`（契约+来源）+ `ActionCatalogService`（目录 = 终端 Schema 投影 + 平台内置登记，实现 `ActionContractSource`）+ `ProviderRegistry`（"动作名→实现"单一出口）。
  - **目录是两处真值的并集，不新引入第三份**：终端动作（来源 terminal）值契约 in/out 为空——终端 Schema 只声明动作名、不含参数契约，"不知道"≠"没有"；平台动作（`ai.stt`/`ai.tts`）契约逐字取自 §5.5。
  - **来源不进配置**（R3）：目录带 `source` 字段，只用于装配与调试面展示，校验/编辑器可用项不因来源分支。
  - **Bean 冲突是 M4 预留的"换实现"时机**：`PlatformActionContracts` 去 `implements ActionContractSource`（`parameter`/`output` 降为普通方法），退化为数据源；`ActionCatalogService` 成为唯一 `ActionContractSource` bean。校验器一行未改。
  - `PlatformStepExecutor` 改走 `ProviderRegistry`（去 `ObjectProvider`），切换 provider 只换 bean，运行时/校验器一行不改。HTTP 外部 provider 是接口的另一个实现，注册层不自带 HTTP 客户端。
  - 下一步 **M8 部署与应用**（依赖 M5/M6，是 M6 完整闭环的上游：上报 token 的 deploymentId/flowKey 签发在 M8 才填）。

- **M8 部署与应用 —— 已完成**（依赖 M5/M6，已解除）。
  - 落地：`orchestration/deploy/DeploymentService`（冻结后真正下发：从冻结计划还原草稿 → `prepareForDeployment` 注入 token → `business.scenes.replace` → 推初始界面激活首个 scene）+ `ScenePlanCodec.scenesOf`/`initialUiOf`（冻结计划还原草稿 / 取初始界面）+ `BusinessConfigService.prepareForDeployment`（上报 token 带 `deploymentId`+`flowKey`，打通 M6 完整闭环）。
  - **上报 token 的 flowKey 取 scene.name**：`SceneCompiler` 产 scene 时把环节 key 写进 scene 的 name，`prepareForDeployment` 按 `scene.name()` 填 flowKey。
  - **离线不下发 + 手动重试**：离线设备记 `skipped`（`device_offline`），不下发不排队（R17）；重试 = 同 deploymentId 再 `deploy`（幂等重推）。
  - **对拍抓出的 M5 编译缺陷**：`SceneCompiler.compileFlow` 补上报条件 `!platformSteps.isEmpty() && !responses.isEmpty()` 导致"本地响应空但平台有步骤"的环节（外部触发器全平台步骤）产空 responses 的 scene，下发被拒。修复：条件放宽为 `!platformSteps.isEmpty()`——留了平台步骤就必须补 `platform.interaction.report`。
  - 端点：`POST /deployments/{id}/deploy`、`GET /deployments/{id}/status`、`GET /deployments/{id}/credential`。
  - 下一步 **M9 执行记录与可观测**（依赖 M5/M6）或 **M10 编辑器接口**（依赖 M1–M4）。M8.3「屏幕归属：谁最近被触发屏幕归谁」的跨业务抢占记账留 M9。

- **M9 执行记录与可观测 —— 已完成**（依赖 M5/M6，已解除）。
  - **执行记录表 M6 已完整落地**（`BusinessRunStore` 六列 + 幂等 + 失败定位 + 清理），M9 补的是**查询面**：`GET /devices/{deviceId}/runs`（最近 N 条）、`GET /runs/{runId}`（单条六列）、`GET /devices/{deviceId}/runs/by-invocation`（幂等反查）。首环节激活记录由 `DeploymentFreezeService.activateInitialFlow` 在 freeze 时 `begin`（`triggerSource=implicit@deploy`）。
  - **重连重投影补真实缺口**：`resendIfActive` 之前只重发 `business.scenes.replace`（规则）、不重推视图；`scenes.replace` 会取消终端激活组、规则组只能随视图下发原子生效，故重连后设备会"界面在、按键不响应"。修复：重发成功后广播 `BusinessScenesAppliedEvent`，复用 `SceneActivationListener` 既有重推链路（视图+规则一起重投影），不新开投影路径。
  - **部署前预检 `preflight` 与 `validate` 互补**：`validate` 答"配置合不合法"（配置期），`preflight`（`GET /deployments/{id}/preflight`，只读）答"现在能不能装上"（部署期，逐台在线性 + `blockingReason`）。预检只读、与 `deploy` 共享判据。
  - 下一步 **M10 编辑器接口**（依赖 M1–M4）→ **M11 旧路径清理**（门禁：真机 v2 回归，= P5c）。

- **M10 编辑器接口 —— 已完成**（依赖 M1–M4，已解除）。
  - 落地：`orchestration/edit/BusinessEditorService`（结构化编辑：环节/步骤/界面增删改查 + 设初始界面 + 一键插转换 + 镜像生成）+ `controller/EditorController`（`/api/v1/sdui/editor/...`，独立于 DebugController 的产品级编辑面）+ 资源抽屉 `GET .../resources`（界面 `UiCatalog` + 值资源 `ValueTable` 统一列出、带产生位置 R26）。
  - **编辑面是结构化操作，不是整份 JSON 覆盖**：下标/重复 key/位置收进平台侧，前端只传"对哪个业务、哪个环节、加什么"；重复 key、越界下标、非法 converter 由平台侧拒绝（不静默覆盖）。
  - **每个编辑操作「改定义 → store.save(source=editor) 落库新版本 → checker.check 校验」一步返回** `(新定义, 版本, 校验结果)`——校验结果（`ConfigProblem` 的 `location`/`converter`）与编辑同一步返回，前端点一条跳对应位置、类型不符 `converter` 直接给该插的动作（M10.2/M10.3）。
  - **一键插转换只认 R13 的 `text ↔ audio`**：`insertConverter` 只接受 `ai.stt`/`ai.tts`，产出名平台自动生成避免撞名；转换是普通步骤可删可换。
  - **细粒度端点复用 `BusinessDefinitionCodec`**：`readFlow`/`readStep`/`readUi` 用「包一层最小定义再取回」的技巧复用 Codec 解析语义，不复制解析规则。
  - 下一步 **M11 旧路径清理**（= P5c，门禁：真机 v2 回归）。迁移工具已在 M1.4 就绪（`NodeWorkflowMigrator` + `BusinessDefinitionMigrationService`），M11 剩：旧 `workflow/` 读取路径退役 + 旧 wire 清理（`business.update`/`display.section`/8 字节头/`audio.abort`/`capability.get`）+ 引用图复核按门禁删除。

- 契约裁决（09-21）：`docs/sdui/terminal/README.md` + 模拟脚本为终端权威输入 → C1–C3 取方案 B（双 hash / 双 Schema 分片 / `business.scenes.replace`）。仍开放：C4（`audio.abort`，脚本未声明，倾向不支持）、M2（配置错误边界）、M3（生产认证）。
- 业务构建已定稿（环节模型，D1–D8 全关闭，R1–R31 决策记录）。关键 R：**R9** 落库清单、**R18** 只一张简单执行记录表、**R21** 首个环节无触发器部署时激活、**R22** 两个槽位（本机必填/对端可选）、**R27** 失败即中止并记录、**R28** 对外凭据第三 token 方向、**R29** 作用域鉴权落在租户表、**R30** 幂等落在执行记录表、**R31** `menu_section` 冲突预检撤销改交互点占用。
- **P5c（= M11）**，准入 = 终端固件全量切换。引用图实测（0.14.2）：候选池 93 = **A 类可整文件删 12** + C 类 81（含 **22 个保留闭包**）；v2 对非 v2 硬依赖 7 类。**主阻塞源 = 接线根 `WebSocketConfig` 旧端点注册，拖住 56 个池内类**；另 25 个滞留类无保留层入口，裁掉入口后自动可删。保留闭包 22 个是真依赖（平台 UI/Section 12 + 事件目录 3 + 节点目录 6 + TTS 1）。**执行顺序**：①只剩 `WebSocketConfig` 旧端点注册两行（`/section-triggers`、`/telemetry/trends` 在契约内属活功能，控制层类**不裁**）；②`ui` 侧解耦已完成，`debug` 层随 P5c 改写；③重跑脚本。⚠ §7.2 的"真实释放量"是**推演上限**。`EventDefinition` 仍被 `EventCatalogLoader` 拖着。分流开关已删（0.12.0），**回滚不能按设备进行**。
- 遗留：`rgb.effect` / `audio.record` 类平台步骤返回 `terminal_action_required`，闭环取决于终端确认 T15。待终端确认的高风险项：二进制帧头布局（T3）、`capability_hash` 算法（T2）、业务配置 JSON 结构（T4）、调色板与索引矩阵位序（T7/T12）、本地响应动作名与参数集合（T13）、下行音频容器（T16）。
