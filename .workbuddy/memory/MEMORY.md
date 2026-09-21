# AgentNexus 项目长期记录

## 文档约定

- `docs/` 是权威来源；设计与实现说明变更时必须同步更新对应 Markdown。
- LCD_085 活跃文档固定为 5 份，均在 `docs/sdui/`：`README.md`（入口）、`PLATFORM_REFACTOR.md`（目标架构与迁移顺序）、`TERMINAL_CONTRACT.md`（端云契约，确认项编号 **C1–C4 / M1–M3**，2026-09-20 由 T1–T16 收敛）、`BUSINESS_BUILDING.md`（业务构建主线，D1–D8 待裁决 + §5 决策记录）、`DELIVERY_CHECKLIST.md`（交付台账）。新内容归入现有职责，不新增平行文档。
- `docs/sdui/terminal/` 是**终端权威素材**（v2 接入指南 + 两个联调脚本），只读不改；`docs/sdui/proposals/` 是**未裁决设计输入**（`business-flow/` 七份），可以矛盾，不得被活跃文档当事实引用；`docs/sdui/archive/` 冻结历史（含 2026-09-20 前的 `lcd085-refactor/<日期>/`、`terminal/TERMINAL_CONFIRMATIONS.md`、`front/CLIENT_API.md`）。
- 旧的 `docs/sdui/lcd085-refactor/*`、`docs/sdui/terminal/TERMINAL_CONFIRMATIONS.md`、`docs/sdui/front/CLIENT_API.md` 路径**已全部归档**，引用它们等于引用历史，需要恢复结论时先在活跃文档中重新核对代码与终端事实。
- 待确认项按**耦合**分批次确认，不按重要性：同批内任一项不一致会让整批无法联调。最小可联通集是连接层（握手 / hash / 帧头 / 错误名）。
- 判断某待确认项是"平台假设待核对"还是"缺输入"：若平台已有实现取值 → 待核对；若平台根本没实现（如五类 Section 字段、Canvas 上限、本地响应动作名全集）→ 缺输入，需终端提供定义，不能问成"你们是不是也这样"。
- 设计文档未定义但必须实现的内容，一律在代码中标注 `// TODO(lcd085-refactor):`；缺口/决策的登记位置随文档体系变更：契约项进 `TERMINAL_CONTRACT.md`，业务构建项进 `BUSINESS_BUILDING.md`，进度与缺口摘要进 `DELIVERY_CHECKLIST.md`。
- 文档体系最近一次整理：2026-09-21（`platform/` → `terminal/`，`platform/业务流程/` → `proposals/business-flow/`，新增 `BUSINESS_BUILDING.md`，修复提案内失效链接）。

## 代码约定

- 重构期采用"新通道并行、旧路径不动"策略：新代码放独立包（如 `sdui/v2/`），旧实现保持原样，收尾阶段一次性剪除旧路径。避免在旧文件里做渐进式改写。
- 协议常量集中声明，不在业务代码里散落字符串字面量（参考 `sdui.v2.protocol.V2Names`、`ProtocolErrors`）。
- 可配置上限与超时集中到 `@ConfigurationProperties`，并在 `application.yml` 写出默认值便于发现。
- 平台侧不镜像终端微观执行状态：设备动作过程状态不进入平台持久模型，只保留业务态与连接态。
- 终端本地响应序列的动作**必须全静态**（无 `$ref`、不依赖平台产物）。业务动态由平台为同一动作签发不同 token 表达，配置里不存在条件/分支/参数表达式。
- 下沉判据只有一条：动作名与参数是否静态、是否依赖平台产物。**不看终端是否需要读自身状态**（`audio.record.toggle` 属于可下沉）。
- 「部署成功」必须等价于「配置能被终端接受」：部署接口在落库前完成组装校验，且组装结束时跑一次下发校验器的干跑（`BusinessConfigService.validate`），不复制校验规则。
- 工作流运行时由 `platform.interaction` 事件驱动，不监听终端输入事件。上下文靠 token 携带的 `contextRef`（`wf:<workflowId>:<triggerNodeId>`）恢复，不按 triggerId 反查。
- 平台步骤在部署时固化进 `NodeWorkflowDeploymentEntity.businessConfigs`，运行时读取而不是按当前定义重新组装 —— 否则工作流被编辑后会与设备侧已生效配置漂移。
- 平台不可请求的动作（能力 Schema `usableIn` 只含 `binding`，如 RGB 灯效、录音）在运行记录里返回 `terminal_action_required` 且 `ok=true`，不退化成旧协议遥控路径。
- 业务 UI 只有一个下发出口 `PrimaryViewPublisher`，单 Section 收敛只在 `SectionViewResolver`。v2 无 Section 级增量更新，Patch 必须在平台侧合成完整 Section。
- **Section 类型门禁只认一处**：v2 `CapabilitySchemaV2.surface.ui.sectionTypes`（经 `CapabilityQueryService.sectionTypes`）。模板创建时的类型存在性由 `SectionTypeCatalog.isValidType` 校验，下发门禁**不再**与平台类型目录求交——那是同一事实的第二处判断，改动必然漂移。
- `SectionTypeCatalog` 的配置来源是 `EventCatalogLoader`（YAML 边界），**不是** `EventRegistry`。它同时被 `ui` 与 `v2` 依赖（v2 经 `SectionDataCodec`），是共享的类型定义源；改它的上游要看引用图，别按包名归属判断。
- **v2 的 WebSocket 线程没有租户**：`sdui_device` 是全局表（`ownerUserId` 列），部署/运行/UI 上下文才是租户表。任何在设备线程上读写租户表的代码都必须经 `DeviceTenantContext` 建立租户。mock 测试不落库，这类缺陷不会暴露。
- 待删除的旧实现统一标注 `@Deprecated(since = "0.10.0")` + 替代项注释，并在 `12_DESIGN_NOTES.md` §7「待清除模块清单」登记，便于按表删除与回滚。
- **但批量标注有假阳性**：重构期统一打标的类里，有被 v2 或 UI 模板域实际依赖的（`SectionPatch` 被 v2 主视图收敛依赖、`SectionTypeCatalog` 被 `SduiUiTemplateService` 依赖）。照 `@Deprecated` 删会**编译通过、测试全绿、功能悄悄消失**。以引用图结论为准逐个核对，假阳性改回"保留 + 写明依赖方"。
- **不做灰度，v2 是唯一协议**：不要为新旧协议并存设计按设备分流的开关或双写路径。设备协议归属不由平台配置决定，旧协议的存废只取决于终端固件切换进度。
- 旧协议栈通过 `List<TopicHandler>` / `List<BinaryFrameHandler>` 由 Spring 收集装配，是整块存活的，没有可以单独删除的孤立死枝；用"零引用"判断 SDUI 的 Controller / Handler 是否死代码会误判。
- 判断某模块的旧代码是否可删，先看它是否仍被同协议的运行时依赖；"其他模块也有同样问题"通常是错的，要靠引用图验证而不是靠印象。
  可删判据三条，缺一不可：①它的**所有引用者**也都可删；②它没有实现"删除集之外的工程内契约"；③它**不是接线根**（`@Configuration` 或实现框架回调接口的类）。第②条必需 —— Spring 按类型注入的实现类天然零显式引用者。第③条必需 —— 接线根（如注册 `/ws/sdui/v2` 的 `WebSocketConfig`）删除后果**不体现在引用图上**，照删会让端点在编译与测试全绿的情况下消失。
  工具：`scripts/sdui-refgraph/refgraph.py`。改代码后重跑即可得到当刻清单；解析时注意 `import a.b.*;` 的通配形式，正则漏了会让整批引用丢失。
  两个配套口径（0.14.1 修正）：**"引用数"≠"释放量"** —— 判断"裁掉 X 能释放几个"必须把 X 视为已删重跑收敛，不是数它引用了几个滞留类（`CapabilityNodeTestService` 引用 5 个、实际释放 **0** 个）；**保留闭包** —— 从保留包求可达集（种子排除接线根与 `controller` / `debug` 待裁层），只筛直接引用者会漏掉间接依赖（直接筛 14 个，闭包 39 个）。
  第三个口径（0.14.2 新增）：**阻塞源归因** —— 给出"把每个滞留类拖住的**保留层入口**"，而不是"谁引用了它"。多数滞留类并非被保留方直接引用，而是陷在旧簇的内部循环里，循环本身不构成保护；没有保留层入口的类**不需要单独改造**，随循环一起消失。用"引用数"排序会得到相反结论。
  **用闭包找"唯一入口"，别急着重构整个包**：整个簇的保留层入口往往只有一两条边且都经过同一个节点（割点）。实测某簇"看起来要重构 `ui` 包"，实际只有两条边（见 0.14.2）。

## 对外接口集

- 契约文档 `docs/sdui/front/CLIENT_API.md`（**2026-09-20 已归档**至 `docs/sdui/archive/2026-09-20-pre-consolidation/front/CLIENT_API.md`）曾是前端/管理端 HTTP 面的权威定义，按闭环组织：上线 → 能力核验 → 编排 → 部署 → 终端本地执行 → 交互上报 → 平台续接 → 观测。接口取舍判据只有一条：**它在闭环某一步上是否承担不可替代的职责**。
- 四条单一来源约束（改接口时必须守住）：在线态 = `DeviceConnectionRegistry`；能力 = v2 `CapabilitySchemaV2`（经 `CapabilityQueryService`）；校验器 = `BusinessConfigValidator`；出站路径 = `PlatformRequestService`（经 `PlatformRequestDispatcher` 供调试域）。出现第二份来源即视为回归。
- 路径一律用 v2 词汇（`actions` / `triggers` / `view` / `requests` / `bindings`），**不复用旧协议词**（`commands` / `sections`）。路径里出现旧词，就一定有人往回接旧模型。
- 能力的 `usableIn` 是前端必须尊重的分界线：只声明 `binding` 的动作平台发不出请求，接口如实返回 `unsupported`，不伪造下行。
- "端点是否仍被前端使用"不要靠印象：跑 `scripts/sdui-front-paths.py` 扫 `static/*.html` 得到调用面。曾据此推翻一处错误的 `@Deprecated "前端未使用"` 注释。
- 扫描器只能看见**字面量路径**：页面里写 `api(devicePath('/requests'))` 这类辅助函数拼接会**静默漏报**（脚本现在会提示"路径不是字面量"）。带参数的路径曾因正则匹配到右括号即止而被截断成半截（0.14.3 修正），截断后的路径无法与控制器端点对账，会把"仍在使用的端点"显示成没人用。
- **§7.2 的"释放量"是推演上限，不是"该删"的结论**（0.14.3 复核）：`/telemetry/trends`（§2.1）与 `/section-triggers`（§2.3）都在接口契约内，属活功能，对应控制层类**不裁**。真正的裁剪对象只有 `WebSocketConfig` 的旧端点注册两行。
- 节点目录真值在 `NodeTypeRegistry`（编辑器与运行时共用），新增节点类型必须同时更新 `WorkflowActionMapper` 的映射并跑登记表一致性用例。
- `/board-types/{board}/section-triggers` 曾记为"接口集里最后一处旧模型泄漏、待改由 v2 Schema 派生"——**该定性已撤销（0.14.1）**。它的输入是平台页面定义与 Section 类型目录（`sdui-event-catalog.yml`），与终端固件无关；`UiSpec` 只有类型名名单，派生三级树不成立；且 v2 已裁决 Section 类型门禁归 `CapabilitySchemaV2` 校验。不阻塞 P5c，无需改写。

## 构建

- 本机 Maven 需绕过 Git Bash 的 `MAVEN_HOME` 反斜杠问题，且每次编译前清掉 `target/maven-status`。
  注意：该目录文件数会触发批量删除保护，`rm` 被拒后 `&&` 链会短路成"构建 1 秒结束"的假象，用 `mv` 改名代替。
  详见用户级 skill `agentnexus-build-verify`。
- 全量测试基线：356 项通过（0.14.2）。
  其中 1 项 `@SpringBootTest`（`DbCrawlerV4ApplicationTests`）依赖外部 MCP 服务可达，偶发 `McpClientAutoConfiguration` 20s 超时导致构建失败而**与代码无关**（判断：`Caused by` 落在 `mcpSyncClients`），重跑即可。

## 待办主线

- **2026-09-21 文档体系整理**：`docs/sdui/platform/` → `docs/sdui/terminal/`（终端权威素材：v2 接入指南 + 两个脚本），`platform/业务流程/` → `docs/sdui/proposals/business-flow/`（明确为未裁决设计输入），新增 `docs/sdui/BUSINESS_BUILDING.md`（业务构建主线，D1–D8 + §5 决策记录）；活跃文档固定 5 份。顺带修掉 `CLAUDE.md` 里已不存在的 `sdui/statemachine/` 与 `docs/sdui/STATE_MACHINE_ARCHITECTURE.md` 等引用。全库文档链接检查 0 断链。**未提交**。
- **契约裁决（2026-09-21）**：确认 `docs/sdui/terminal/README.md`（lcd085.v2 指南）+ 模拟脚本为终端权威输入 → C1–C3 取方案 B（v2 双 hash / 双 Schema 分片 / `business.scenes.replace`），M1 已提供。代码改造清单见 `TERMINAL_CONTRACT.md` §7（能力协商、业务配置、`display.section.set`、单字节 Binary 头）。仍开放：C4（`audio.abort`，脚本未声明，倾向不支持）、M2（配置错误边界）、M3（生产认证）。
- **业务构建已确认（2026-09-21）**：D2 值传递用 `@name` + `text/number/series/image/audio` 五契约 + 编译报错（转换器显式插入）；D3 部署即冻结版本、token 由 `(deploymentId, bindingIndex)` 派生并随重部署作废。**D1（编排形态：线性绑定数组 vs 保留节点图）与 §4.1（scene 设备全局性、按键语义 P1/P2/P3）用户要求后置**，待单独讨论；在此之前不要按任一种形态改代码。
- **0.14.0 已完成**：闭环接口集（契约 `CLIENT_API.md` + 全部控制器改写 + `CapabilityQueryService` / `PlatformRequestDispatcher` / `DebugStreamHub`）、在线态单一来源落地。
- **0.14.1 已完成**：撤销 Q10、修正引用图两处口径（释放量逐个推演、保留闭包）、纠正两处误标弃用。代码仅注释变更。
- **0.14.2 已完成（T17 结项）**：切两条边解耦 `ui`/`v2` 与旧能力·事件模型，保留闭包 **39 → 22**。
  ① `ui.SduiUiTemplateService → DeviceCapabilityProjection` 改为经 `CapabilityQueryService.sectionTypes(deviceId)` 读 v2 Schema 的 `surface.ui.sectionTypes`；
  ② `section.SectionTypeCatalog → EventRegistry` 改为 `EventCatalogLoader`。
  **T17 的原始边界是错的**："三个 ui 服务都要改"不成立——`DevicePrimaryUiService` / `WorkflowUiContextService` 只依赖 `section/` 平台 UI 模型，从未引用旧能力模型。**A 类仍 12**，出闭包 ≠ 立即可删。
- **0.14.3 已完成（P5c 5.18 结项）**：新建 `static/sdui-v2-console.html`（能力 Schema → 请求下发 → 主视图 → 实时流四页签），让原本**无任何调用方**的 v2 调试端点（`/request`、`/view`、`/view/state`、`/requests*`、`/events/stream`）有了调用方。旧三页**不改造**——它们本身在 P5c 待删清单里，且停在"节点目录驱动"的编排视角。同时修正 `scripts/sdui-front-paths.py` 的路径截断与"非字面量"漏报。**不改可删集**，价值是把 P5c 的验收手段提前备好。
  → 页面路径必须写成完整字面量，否则扫描器看不见（见"对外接口集"节）。
- LCD_085 平台侧升级 **P5c**（准入=终端固件全量切换）：按 `12_DESIGN_NOTES.md` §7 清单删除旧协议路径。分流开关已删除（0.12.0），**回滚不能按设备进行**，只能一次性完成。
  引用图实测（0.14.2）：`sdui` 主代码 = v2 54 + 非 v2 165，保留包 71，接线根 1，候选池 93 = **A 类可整文件删 12** + C 类 81（其中 **22 个属保留闭包**，较 0.14.1 的 39 已收敛）。
  v2 对非 v2 的硬依赖 **7 个类**；`sdui` 外零引用。
  **执行顺序**：① **只剩 `WebSocketConfig` 的旧端点注册两行**（0.14.3 依 §4.24 收窄：`/section-triggers` 与 `/telemetry/trends` 均在接口契约内，对应控制层类不裁，原"三处共释放 5 类"实为"一处释放 2 类"）；② `ui` 侧解耦已完成，`debug` 层随 P5c 改写；③ 重跑脚本，旧协议簇才真正进入可删集。
  ⚠ §7.2 表里的"真实释放量"是**推演上限**（"假如删掉能释放几个"），不是"应当删除"的结论。
  **主阻塞源已定位**：接线根 `WebSocketConfig` 的旧端点注册，拖住 **56** 个池内类。另有 **25 个滞留类无保留层入口**——只陷在旧协议簇内部循环里，裁掉入口后自动可删，**不需要单独改造**。
  **保留闭包 22 个是真依赖，不是待清理对象**：平台 UI/Section 模型 12 + 事件目录配置 3 + 节点目录 6 + TTS 1。`SectionTypeCatalog` **不是"ui 专属"**（v2 经 `SectionDataCodec` 同样依赖）。
  `EventDefinition` 仍被 `EventCatalogLoader` 拖着（loader 从同一份 YAML 同时构建事件定义与类型条目）；释放它需 P5c 拆 YAML 的 `commands` 与 `sections.types`。
- P5b 遗留未闭环项：`rgb.effect` / `audio.record` 类平台步骤（能力 Schema 只声明 `usableIn=binding`）返回 `terminal_action_required`，能否闭环取决于终端确认 T15。
- 新协议对接前需要与终端确认的高风险项：二进制帧头布局（T3）、`capability_hash` 算法（T2）、业务配置 JSON 结构（T4）、调色板与索引矩阵位序（T7/T12）、本地响应动作名与参数集合（T13）、下行音频容器（T16）。
