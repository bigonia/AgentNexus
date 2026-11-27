# AgentNexus 项目长期记录

## 文档约定

- `docs/` 是权威来源；设计/实现变更必须同步更新对应 Markdown。
- LCD_085 活跃文档固定 **6 份**，均在 `docs/sdui/`：`README.md`、`PLATFORM_REFACTOR.md`、`TERMINAL_CONTRACT.md`（C1–C4 已裁决，仅 M3 生产认证开放）、`BUSINESS_MODEL.md`、`BUSINESS_BUILDING.md`（决策 §5 + 计划 §6 M0–M11 + 开发方式 §7）、`DELIVERY_CHECKLIST.md`（§6 模块进度表、§6.13 对拍基线）。新内容归入现有职责，不新增平行文档。`docs/sdui/2026-10-10/AGENT_ACCESS_DESIGN.md` 是 Agent 接入（原子能力开放）的设计边界记录。
- `docs/sdui/terminal/` 是终端权威素材（只读）；`proposals/` 是未裁决设计输入（可矛盾，不得当事实引用）；`archive/` 冻结历史。旧路径 `lcd085-refactor/*` 等已归档。
- 设计未定义但必须实现的标 `// TODO(lcd085-refactor):`；登记位置：契约项 → `TERMINAL_CONTRACT.md`，业务构建项 → `BUSINESS_BUILDING.md`，进度与缺口 → `DELIVERY_CHECKLIST.md`。
- 待确认项按耦合分批确认；"平台假设待核对"vs"缺输入"：平台已有取值 → 待核对；平台未实现 → 缺输入，需终端给定义。

## 开发方式（`BUSINESS_BUILDING.md` §7）

- 单位是**工作项**（模块下可独立验证的最小增量），一项验证通过才开下一项。
- 验证分层：**L3 端到端联调（首选）> L2 外部调用 > L1 编译 > L0 单测**。用户明确不要过多单测、单测不作门禁；只有逻辑无法外部观测（hash、二进制编解码、校验器分支）才补聚焦测试。既有测试必须保持可运行。
- 状态回填必须附**可重放**证据（命令 + 期望输出，或落库/日志位置）。
- 接口权限开发期放行：`SecurityConfig` 已 `permitAll` 掉 `/api/**`、`/ws/**`；禁止为测试改 `JwtRequestFilter`/`JwtUtil`。
- 前端不在本仓库：UI 能力以"能被外部调用"的 HTTP 接口为交付形态。
- 每个工作项开工前过 §7.5 五问（有模型依据？踩旧概念？超范围？动旧路径？证据怎么产生？）。
- 起服务必须显式钉端口 `--server.port=18080`，加 `--spring.ai.mcp.client.enabled=false`。命令见台账 §6.13。
- 终端模拟器必须加 `-u`；`/tmp` 日志用 Grep 工具查。
- 起平台用 Bash 工具 `run_in_background=true` 直跑 `./mvnw spring-boot:run`，不要 `nohup` 包脚本。

## 代码约定

- 重构期"新通道并行、旧路径不动"：新代码放独立包（如 `sdui/v2/`），收尾一次性剪除。
- 协议常量集中在 `V2Names`/`ProtocolErrors`；可配置上限与超时集中到 `@ConfigurationProperties` 并在 `application.yml` 写默认值。
- 平台侧不镜像终端微观执行状态（只保留业务态与连接态）。
- 终端本地响应序列的动作必须全静态；下沉判据只看动作名与参数是否静态、是否依赖平台产物。
- 「部署成功」=「配置能被终端接受」：落库前组装校验 + `BusinessConfigService.validate` 干跑，不复制校验规则。
- 平台步骤在部署时固化进 `NodeWorkflowDeploymentEntity.businessConfigs`（D3「部署即冻结」），运行时读部署记录。
- 不可平台请求的动作（`usableIn` 只含 `binding`）返回 `terminal_action_required` 且 `ok=true`。
- 业务 UI 唯一下发出口 `PrimaryViewPublisher`；单 Section 收敛只在 `SectionViewResolver`。
- Section 类型门禁只认 v2 `CapabilitySchemaV2.surface.ui.sectionTypes`（经 `CapabilityQueryService.sectionTypes`）；`SectionTypeCatalog` 来源是 `EventCatalogLoader`（YAML 边界）。
- v2 WebSocket 线程没有租户：`sdui_device` 是全局表（`ownerUserId` 列），设备线程读写租户表必须经 `DeviceTenantContext`。mock 测试不落库，这类缺陷不会暴露。
- 不做灰度，v2 是唯一协议。待删旧实现标 `@Deprecated(since="0.10.0")` 但批量标注有假阳性，须以引用图逐个核对。
- 可删判据三条缺一不可：①所有引用者也都可删；②没实现"删除集之外的工程内契约"；③不是接线根（`@Configuration`/实现框架回调）。工具 `scripts/sdui-refgraph/refgraph.py`；三个口径：释放量（视已删重跑收敛）、保留闭包、阻塞源归因。
- 节点目录真值在 `NodeTypeRegistry`；跨包依赖 `business` → `capability`，反向禁止。
- `Map.copyOf` 不接受 null；"契约名写错"保留 null 让校验层报出来（用 `ModelCollections`）。

## 对外接口集

- 四条单一来源约束：在线态 = `DeviceConnectionRegistry`；能力 = v2 `CapabilitySchemaV2`（经 `CapabilityQueryService`）；校验器 = `BusinessConfigValidator`；出站路径 = `PlatformRequestService`（经 `PlatformRequestDispatcher`）。出现第二份来源即回归。
- 路径一律用 v2 词汇（`actions`/`triggers`/`view`/`requests`/`bindings`），不复用旧词。
- 接口取舍判据：它在闭环某一步上是否承担不可替代的职责。
- `usableIn` 是前端必须尊重的分界线：只声明 `binding` 的动作平台发不出请求，接口如实返回 `unsupported`。
- "端点是否仍被前端使用"用 `scripts/sdui-front-paths.py` 扫 `static/*.html`，注意拼接路径静默漏报。

## 构建

- 本机 Maven 需绕过 Git Bash 的 `MAVEN_HOME` 反斜杠问题，编译前清 `target/maven-status`（用 `mv` 改名，`rm` 被批量删除保护拒后 `&&` 链短路成"构建 1 秒结束"假象）。详见用户级 skill `agentnexus-build-verify`。
- 全量测试基线 **412 项通过**。`DbCrawlerV4ApplicationTests` 依赖外部 MCP 可达，偶发 20s 超时失败与代码无关，重跑即可。

## 待办主线

> 各模块完整证据在 `DELIVERY_CHECKLIST.md` §6.0–§6.23 与每日日志；此处只留当前状态 + 跨模块不变量。

- **M0–M10 全部已完成（已实现）**，对拍基线：M0 21/21、M1 12/12+11/11、M2 24/24、M3 24/24、M4 31/31、M5 13/13、M6 10/10、M7 12/12、M8 13/13、M9 15/15、M10 18/18。全量测试 412/412。
  - 关键落地：`DeviceTaskExecutor`（deviceId 散列单线程跑道 + 有界队列）；7 张表（定义/版本/部署/运行/token/主视图快照/能力快照）；环节模型 + `@引用名`；对外凭据 `EXTERNAL`（`xc_`）；`contextRef` 统一 `biz:<businessId>:<flowKey>`；下沉判定规则；`FlowRuntimeService` + `FlowInvocationGuard` + `PlatformStepExecutor`（`ai.tts`/`ai.stt`/`ui.show`/`audio.play`）；`ActionCatalogService` + `ProviderRegistry`（动作名→实现单一出口）；`DeploymentService`（离线不下发+幂等重推）；`BusinessRunStore` 查询面 + 重连重投影（重发 scenes.replace 后广播 `BusinessScenesAppliedEvent`）；`BusinessEditorService` + `EditorController`（结构化编辑，改定义→落库→校验一步返回）。
  - 首环节步骤必须编 platformSteps（`compileInitialFlow`）；冻结计划固化 `uis`；`ScenePlanCodec.stepToMap` PLATFORM 形态回落 `step.step().action()`；上报 token flowKey 取 scene.name；R8 独占资源串行化不叠准入层；M0 对拍暴露的"线程/租户身份"型缺陷共性：谁在哪个线程、以哪个身份执行。
- **下一步 M11 旧路径清理（= P5c）**，门禁：真机 v2 回归。候选池 93 = A 类可整文件删 12 + C 类 81；主阻塞源 = `WebSocketConfig` 旧端点注册（拖 56 类）；保留闭包 22 是真依赖。迁移工具 M1.4 已就绪。分流开关已删（0.12.0），回滚不能按设备进行。
- **Agent 接入（2026-10-10）**：三阶段开放（①原子能力 → ②业务使用 → ③业务管理）。**第一阶段已完成**（`sdui/agent/` + `AgentAccessController` /api/v1/sdui/agent/** + `AgentMcpController` /api/v1/sdui/mcp/agent + V14 审计表）：设备发现（账号内全量、profileId=cap_+SHA256 内容 hash 去重、knownSchemaOf 离线可读）、七类原子操作（speak/tone/play_audio/light/light_off/show_page/show_image/play_canvas，multipart 一次提交、简单成功/失败响应）、简单审计日志（sdui_agent_access_log）、MCP 与 HTTP 共用执行逻辑。执行逻辑零新造（音频=DebugOperations、灯光=PlatformRequestDispatcher、视图=DisplayCommandService+IndexedImageEncoder 转 public、解码=AudioConversionService 转 public）。接口形态定案与验证证据在 `docs/sdui/2026-10-10/IMPLEMENTATION.md`。**未做**：凭据签发（设计 §6）、审计保留策略、第二/三阶段。已知行为：Canvas 末帧可能被 latest-wins drain 丢弃（与业务 canvas.play 一致）。
- **既有测试失败 2 项（非本轮引入）**：`DbCrawlerV4ApplicationTests` 引用 V7 已删的 business_version 列；`BusinessDefinitionApplicationServiceTest` NPE（2026-10-10 上午用户改动）。当前基线 468 项。
- 契约裁决（09-21）：C1–C3 方案 B（双 hash / 双 Schema 分片 / `business.scenes.replace`）。仍开放：C4（`audio.abort`，倾向不支持）、M2、M3。
- 业务构建已定稿（D1–D8 关闭，R1–R31）。关键 R：R9 落库清单、R18 单张执行记录表、R21 首环节部署时激活、R27 失败即中止、R28 对外凭据第三 token 方向、R29 作用域鉴权落租户表、R30 幂等落执行记录表、R31 `menu_section` 冲突预检撤销。
- 遗留：`rgb.effect`/`audio.record` 平台步骤返回 `terminal_action_required`（待终端 T15）。待终端确认高风险项：T3 二进制帧头、T2 capability_hash 算法、T4 业务配置 JSON、T7/T12 调色板与位序、T13 本地响应动作、T16 下行音频容器。
