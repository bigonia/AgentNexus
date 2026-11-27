# SD 卡平台开发任务与验收

> **平台改造依据已更新：** 本轮开发先读 [平台简化实现指导](PLATFORM_IMPLEMENTATION_GUIDE.md)。本文中与其冲突的版本、分配、归档、desired/observed 及用户校验设计已被覆盖；终端补充仍须按 [终端确认单](TERMINAL_CONFIRMATION.md) 确认，不代表固件已实现。

日期：2026-10-14。当前交付范围为平台SD资源库、设备资源分配/同步、终端本地图片与音频消费及管理界面；业务配置/部署资源集成（T7–T8）不属于本轮。任务表是本目录唯一进度入口。类名、表和接口遵循[实现约定](IMPLEMENTATION_DESIGN.md)，wire遵循[协议](../../../terminal-interaction/sd-resources/SD_CARD_PROTOCOL.md)。终端最小补齐项已按[平台说明§11](SD_CARD_PLATFORM.md#11-平台咨询结论与最小补齐要求)定案；新增能力仍待固件实现/Schema发布，不据文档更新将任务标已实现。

## 1. 顺序与进度

| 编号 | 任务 | 前置 | 状态 | 代码/验证证据 |
| --- | --- | --- | --- | --- |
| T0 | 能力与协议接入基线 | 无 | 部分实现 | `TerminalSchemaProjection` 合并 `events`/`sd_events`；`CapabilitySchemaV2` 增加传输/图片/音频能力门禁；新增 `0x41` 及其下行方向属性、SD 命令/事件名称、协议错误值和 `SdResourceBlockCodec`；路由按协商能力拒绝未声明操作。尚缺真实/确定性新 Schema 样本核对与固件字段门禁验收。 |
| T1 | SDR1 资源库与不可变版本 | 无；最终门禁接 T0 | 已实现 | `resource/catalog/SdrResourceCodec` 流式校验 SDR1 与完整 SHA-256；租户隔离内容寻址存储、临时文件启动清理；`V18__sdui_resource_catalog.sql` 和资源/不可变版本实体；资源上传、列表/详情、元数据修订、版本上传、归档和内容流 API。T6增加PNG/JPEG和WAV转换入口。`./mvnw -DskipTests compile` 成功。 |
| T2 | 请求/事件关联与连接隔离 | T0 | 部分实现 | `PlatformRequestService.prepare/dispatch` 捕获并校验连接代次；`DeviceSender` 提供代次保护发送；新增 `SdEventAwaiter`、`SdResourceEventSink`、`SdCommandService`，支持先注册再发送、result+事件双证据、块 ACK 关联及精确 offset 检查；旧代次入站消息丢弃，断开/接管/超时清理等待；T4传输、T5消费和T3对账已使用统一SD命令服务。尚缺协议模拟场景验收。 |
| T3 | 设备分配与全量对账 | T1、T2 | 部分实现 | `V19__sdui_device_resource_state.sql`、手工分配来源和设备存储快照持久化；设备资源 API 提供显式版本分配/撤销与派生 ready 状态；`SdInventoryReconciler` 通过先查 storage 再逐页收集，严格校验 uint32 generation/游标/重复 hash/资源限制/pending_transfer，遇代次变化有界从头扫描，完成后才原子发布；断开/接管/runtime ready 会令旧快照失效，新增runtime ready即时和在线设备周期对账调度。尚缺模拟分页验收。 |
| T4 | 单设备可靠传输与任务恢复 | T1、T2、T3 | 部分实现 | `V20__sdui_resource_sync_jobs.sql` 与租户隔离任务服务，按设备/hash去重，queued/running/waiting等状态和租约恢复；同步控制器提供job查询/重试/取消；`ResourceSyncService` 串行单设备 begin→块确认→commit→全量对账，受终端/平台限制分块、丢ACK查progress、旧连接保护、bounded退避和重连恢复；取消先查 pending_transfer，abort后再查状态确认槽已释放；完整资源损坏时progress复核、确认损坏后移除并从零重传。仍缺模拟终端故障序列验收和平台/设备掉电验证。 |
| T5 | 本地消费与保护回收 | T3、T4 | 部分实现 | 新增 `ResourceConsumptionService` 与设备资源 show/play/stop/audio-status API；图片失败后查询status保护当前画面；PCM play接受后立即返回，持久记录播放操作并通过事件/status轮询更新终态，重连后恢复查询；本地消费限于当前完整对账快照中已分配且 `ready_verified` 的 SDR 版本。新增设备内容 remove API，已分配内容/快照过期/pending_transfer均拒绝，成功后重新全量对账；取消传输通过T4并以storage.status确认。尚缺主场景恢复接入和真实终端消费/回收验收。 |
| T6 | 最小管理页面与素材转换 | T1–T5 | 部分实现 | 前端新增资源API/类型、`ResourceLibrary.vue` 上传/追加版本、元数据编辑/归档；终端详情SD资源面板支持分配、同步任务进度/取消、消费与停止音频，并轮询异步播放操作。`SdrImageConverter` 将PNG/JPEG按固定白底居中缩放128px和4-bit灰度规则转换（输入≤16MiB、解码≤4MP）；`SdrPcmConverter` 将WAV转22050Hz单声道有符号16-bit PCM（输入/输出均有大小限制）。本轮 `npm run build:test` 成功；调试台复用和转换器压力/超时验收未完成。 |
| T7 | 固定资源依赖与异步部署门禁 | T3–T5 | 本轮范围外（用户明确暂缓） | 不纳入本轮完成条件。 |
| T8 | 资源动态菜单、token 与运行中刷新 | T6、T7 | 本轮范围外（用户明确暂缓） | 不纳入本轮完成条件。 |
| T9 | 设备端到端验收 | T0–T6 | 待真实设备/固件 | 需有终端与固件交付；当前未做真机联调。 |

本轮目标推进 T0–T6 的平台资源功能；T7–T8 暂缓。T9 需要真实终端与固件能力，代码编译不能替代设备验收。

每项结束在上表填实际状态与代码/命令/结果；篇幅较长的证据写在对应任务末尾。不能将以下验收清单自动当成已有测试或已通过结果。

## 2. 任务卡

### 2026-10-14 开发记录

- 调试台SD命令参数修复：ActionCatalogService补齐清单、begin/progress/commit/abort、remove、图片/音频消费的契约参数及中文说明；DebugWorkbench识别storage/display/audio四个无参数命令并显示中文操作名。PlatformRequestDispatcher发送这些命令时省略body，inventory仍发送参数对象；非空参数明确拒绝，避免body:{}触发终端invalid_request。后端`./mvnw -DskipTests compile`、前端`npm run build:test`成功；未进行设备联调。
- 启动故障修复：V18已于本地数据库执行后被改写，导致Flyway checksum mismatch（数据库`-166644392`，改写后`-951713430`）。恢复V18原始内容并核对原校验和；新增`V18_1__resource_version_ownership.sql`，在V19引用复合键之前独立增加版本归属唯一约束并加强当前版本外键，不修改Flyway历史或关闭校验。本地V18.1/V19/V20迁移成功，重复启动校验22条迁移且无待执行项。
- 启动后HTTP验证发现springdoc 2.6.0与Spring Boot 3.5.5的`ControllerAdviceBean`不匹配；调整为springdoc 2.8.13，并在dependencyManagement将Spring AI间接引入的swagger-annotations-jakarta统一为2.2.36，与swagger-core一致。`./mvnw -DskipTests clean compile`及依赖调整后compile成功；使用macos profile、8080端口、临时`--spring.ai.mcp.client.enabled=false`启动成功，`GET /v3/api-docs`返回200、OpenAPI 3.1.0并包含18条SD资源路径。`/actuator/health`受现有认证保护，匿名401不作为健康失败。未运行单元测试、外部MCP或设备联调；验证进程结束后释放8080，供IDE重新启动。
- 本轮完成 T1 SDR1 资源目录首版，并继续推进 T0 能力/协议接入；保留工作区既有未提交改动。
- 未新增或运行单元测试，按用户要求处理。`./mvnw -DskipTests compile` 编译 420 个源文件成功；仅出现仓库既有 Lombok/deprecation/unchecked 警告。
- T0 的 binary uplink 方向拒绝已由现有 `SduiV2MessageRouter.onBinary` 执行；新增 `0x41` 不属于终端上行类型。
- T2 关联/代次代码已接入，`./mvnw -DskipTests compile` 再次成功（423 源文件）；尚未运行模拟终端或事件注入验收。
- T3 设备分配、快照数据模型、设备 API 和分页收集器已接入；最近 `./mvnw -DskipTests compile` 成功，编译 430 个源文件；尚未运行模拟终端、数据库迁移或事件注入验收。
- T3 增加 runtime ready 触发与在线设备周期对账；T4 同设备任务表、续传协调器、重试/取消和租约恢复；T5 接入 ready 资源的图片显示与 PCM 播放/停止/状态 API。`./mvnw -DskipTests compile` 成功（438源文件）。
- T6 建立资源库页面/API、设备详情资源面板（assignment/sync polling/cancel/show/play/stop/remove）、PNG/JPEG与WAV转换入口；remove前检查assignment/pending-transfer/快照并成功后重新对账。最终 `./mvnw -DskipTests compile` 编译441个源文件成功，`npm run build:test` 成功。本轮未新增或运行单元测试；T7/T8尚未开发，T9需真实终端和固件端验收环境。
- 后续平台收尾：完整资源损坏恢复、`pending_transfer` 缺失时拒绝误判空槽、音频播放接受即返回并以持久任务/status查询恢复；用户将业务配置T7–T8明确排除在本轮范围之外。
- 收尾验证：`./mvnw -DskipTests compile` 成功（441源文件）；前端 `npm run build:test` 成功。未新增或运行单元测试。前端构建生成的 `components.d.ts` 无关差异已恢复。

### T0：能力与协议接入基线

**目标**：平台识别真实 SD 能力，能表达下行0x41；不开始业务菜单开发。

改动入口：`v2/capability/TerminalSchemaProjection`、`CapabilitySchemaV2`、`v2/protocol/{V2Names,ProtocolErrors,BinaryDataType,BinaryFrameCodecV2}`，必要时同步管理端能力投影。

交付：

- 投影现有SD命令、sd_events及限制，并为补齐后的command schema接入pending_transfer、display.resource.status、audio origin_request_id/reason和实际错误值；新增能力提升command schema版本，版本以实际交付为准，UI格式未变无需升UI schema。与原events去重，不改变协商hash。
- `0x41` 标明仅平台→终端；上行收到该类型必须拒绝。通用帧长度限制仍生效。
- `SdResourceBlockCodec` 编码16字节transferId、LE offset/length；类型字节由通用编码器添加。
- 记录终端最小交付门禁：uint32、持久pending_transfer、当前图片status、音频origin_request_id、begin格式/完成检查对齐、清理失败反馈、有界查询等待；不新增verify/remount，不要求主动通知、busy细分、播放历史、pin。固件未交付标外部阻塞，不伪造修复状态。

完成标准：真实或确定性Schema样本可投影命令和事件，缺SD命令时明确unsupported；一个已知块编码总长=23+数据长，无重复类型字节；2147483648/4294967295在平台解析/存储不溢出，小数/负数/越界拒绝；新增能力未协商不启用。可用代码核查或小型编码核对脚本验证，不强制新单测。

### T1：资源库、SDR1 和版本

**目标**：生成合法、可重复校验的完整资源，保存业务ID与内容hash的映射。

改动入口：新增 `resource/catalog`、`resource/contract`、资源库控制器和下一可用Flyway迁移。根据当前租户实体模式实现资源/版本表；后续表可在各任务迁移中增加。

交付：

- 完整SDR1编码/验证器：小端头、保留字节为0、索引MSB优先、PCM采样格式、总大小限制、全文件SHA-256。
- 持久目录配置、临时文件清理、内容路径去重、文件流式读取接口。
- 资源创建、列表/详情、元数据修订、内容版本、归档接口；不返回服务器绝对文件路径。
- 首先支持合法.sdr直接上传，不能再次包头；T6前补齐PNG/JPEG和音频转换，不把它们原样传终端。

完成标准：核对16×16/1bpp图片总长96字节、128×128/4bpp图片总长8256字节；PCM含头总长=64+偶数负载。拒绝错误magic、保留位、非方图、非法palette/index、空PCM、超过8MiB。相同文件不重复存储，修改标题不改hash，替换二进制不移动已有分配。只有编码器固定量化/转换参数后的同一输出才应保持同hash，不承诺不同转换器版本输出一致。

### T2：请求/事件关联与生命周期

**目标**：把“result接受”与“事件证明完成”分开，并解决事件先到的问题。

改动入口：改 `PlatformRequestService` 为 prepare/dispatch统一内部实现；新增 `v2/resource/{SdCommandService,SdEventAwaiter,SdResourceEventSink}`；扩展 `DeviceSender` 发送代次门禁；接入disconnect/takeover事件。

交付：

- 可预登记requestId的请求句柄，SD事件等待在发送前建立。
- 请求事件与块确认分别关联，接收端检查device/generation/hash/预期事件及offset；图片/音频状态以request_id关联查询、origin_request_id关联原始show/play，不混用。generation_changed为失败result加仅含request_id/generation的诊断事件，能够触发重扫。
- 无body严格省略，查询使用新ID；result失败、超时、取消、接管时清理所有future/定时器。
- 发送检查expectedConnectionGeneration，禁止旧任务在新连接发块；接收线程只推进状态，不同步等待设备后续回包。

完成标准：用模拟终端或事件注入核对 event→result、result→event、失败result、重复event、超时、旧连接event、全零transferId、空request_id块确认、generation_changed失败配套事件、同hash不同origin身份。单有ok=true不会完成传输；每种终态均无残留等待。

### T3：分配、存储快照与对账

**目标**：给所有调用者提供唯一、可信的设备资源视图。

改动入口：新增 `resource/device`、分配/存储表和控制器；接入DeviceRuntimeReady/断开/接管生命周期。

交付：

- manual/deployment来源、显式versionId分配、同hash合并同步、旧版本保护。
- storage查询包含持久pending_transfer（null或sha256/type/size/safe_offset）；查询busy/字段不可读不能视为空槽。有代次完整分页暂存完成后一次发布，代次变化有界重扫；generation仅比较相等，不能比较大小/推算资源数。
- ready派生规则、快照有效性、observedAt/reason；消费/介质错误使对应证据失效。已知完成hash以progress重算hash/检查格式和完成状态，不加verify；inventory仍无全量hash保证。不可用介质处理后重启，重新握手/等待ready/全量对账，不新增remount。
- 周期对账与错误触发对账，同设备串行；未知hash只留技术清单，不纳入业务集合。

完成标准：空/1/8/9/128项清单；分页期间generation变化；高位uint32；重复/不前进next；中途断线和失败；desired有但observed无、observed有但desired无、type/size不一致；只有完成全扫才做删除差异。离线旧清单不会仍显示ready。缺陷固件下明确阻塞，不每页传0。补充pending_transfer重连/重启恢复、generation回绕跳过0、hash损坏后progress确认/剔除、查询锁忙返回busy且控制分发可继续。

### T4：可靠传输、持久任务与恢复

**目标**：完整上传、去重、续传，始终只允许一个未确认块。

改动入口：新增 `resource/sync`、job表、`v2/resource/SdTransferService`，复用T2/T3。任务表kind同时覆盖transfer/reconcile/consume/remove/abort，按需增加参数；只有transfer活跃任务使用设备/hash部分唯一索引。

交付：

- queued/running/waiting/succeeded/failed/cancelled与租约，HTTP返回jobId和实际状态。
- begin→逐块确认→commit→complete，offset包含SDR1头；限速/重试不占WS接收线程。
- 丢确认查progress、error偏移不采信、重连新transferId begin；同连接begin重试维持ID。
- busy/queue_full有界退避；任务去重、取消/abort、崩溃恢复。通过pending_transfer找回槽，仍属desired则begin恢复，否则同步协调器显式abort并确认释放；查询只发现不授权，不能盲删或要求用户重复确认常规恢复。
- 临时commit的hash/格式失败先abort确认后从零上传，不能只begin续接坏前缀；完整资源损坏走progress核验/剔除、必要时remove后重传。清理失败保留待处理状态，不把旧abort的ok:true当删除成功。

完成标准：正常图片/音频、重复资源begin-complete且修正后offset=总大小（旧实现0仅作为现状记录）、4096整块与尾块、非对齐续传、ACK丢失、块错误伪offset、commit只回result、commit事件丢失、断线/接管、模拟掉电offset回退、终端静默丢块、槽被未知hash占用后从pending_transfer找回、unlink/描述文件清理失败、big-file查询有界等待。资源直到complete才ready；记录中的展示进度不能成为恢复依据。

数据库事务和连接锁不能覆盖整个文件传输；大文件不会一次性加载进内存。实际掉电持久性必须留T9硬件验证。

### T5：本地消费与保护回收

**目标**：用户可以显示SD图片、播放/停止本地PCM，失效能够纠正，删除遵守平台引用保护。

改动入口：新增消费服务；接入现有音频OperationControl与场景准入；扩展DisplaySessionService/SectionViewResolver/恢复路径；增加消费及remove/abort API。

交付：

- show等displayed，丢失则先display.resource.status查询当前视图；校验origin/source/hash/实际scene，失败替换不能覆盖旧成功视图，重发show须重新准入。
- play/status/stop/终态以origin_request_id识别原play，同hash重复播放不混淆；正常取消reason与error分开，支持长任务状态查询，不要求播放历史。
- 本地/网络来源切换显式stop，新本地播放替换旧会话使旧等待superseded。
- 显示归属、资源图片快照和主场景恢复；不得创建新的显示发送器。
- 取消manual分配与物理remove分离；活跃/候选/准备中依赖受保护；remove/abort幂等操作及失败可观察。

完成标准：显示/播放成功与失败、终态事件丢失、图片已被模板/Canvas/系统覆盖、失败show后旧图片仍显示、音频同hash两次play的origin不同、status与较早播放不相干、播放被替换/录音打断、下载与播放冲突、已显示图片无句柄但有业务引用、resource_in_use、重复remove/abort、断线取消待清理。不能以文件在inventory中证明已经显示或播放。

### T6：最小管理页面与常见素材转换

**目标**：不使用手写WS JSON即可完成上传→分配→同步→消费→取消→回收。

前端改动：`src/api/sdui-resources.ts`、`src/types/sdui-resource.ts`、`views/sdui/resource/ResourceLibrary.vue`、`terminal/components/DeviceResourcesPanel.vue`、TerminalDetail与导航入口；DebugWorkbench复用面板/接口。开工先读前端仓库AGENTS.md。

后端补齐：PNG/JPEG确定转换参数、受控音频转换、统一错误DTO；限制上传输入大小与解码像素数、转换并发/超时，转换后再次校验完整SDR1。

完成标准：界面能区分assigned/transferring/ready/unavailable、旧快照过期、accepted与实际终态；展示进度、错误、重试及显式删除/取消入口。替换内容后分配仍固定旧版本，需明确选择升级；归档不破坏已有业务。常见图片/音频可转资源，转换器缺失/格式错误明确失败。执行前端 `npm run build:test`，后端做适当编译；记录失败的具体范围，不覆盖无关改动。

### T7：固定依赖与异步部署门禁

**目标**：新业务依赖的文件准备完成之前，不进入已有runtime.apply。

改动入口：`orchestration/resource/ResourceDependencyResolver`、业务codec/校验、CompilationService、部署快照、DeploymentService、相关前端部署状态和安装按钮。

交付：

- 固定资源引用与类型校验、冻结版本清单、部署来源保护。
- preparingResources异步阶段/准备jobId，避免沿用30秒同步等待装大音频。
- 准备后重验部署revision/连接/ready，短租约进入应用；失败不激活，完成替换后才释放旧引用。
- 已有多个部署和导航的整机规则投影继续生效，不能下发只有本次业务的局部替代配置。

完成标准：必需资源缺失/失败/离线不激活；准备期间旧业务仍能执行；资源准备期间用户取消或重新编辑部署，旧job不继续安装；更新二进制不偷偷改变冻结版本；新安装中途失败保留保护并记录不确定应用状态；多个业务共享hash不能被其中一个卸载误删。

### T8：资源菜单与自动刷新

**目标**：同模板不同设备生成各自就绪资源菜单，后续资源/元数据变化自动刷新。

改动入口：扩展UiResource、BusinessDefinitionCodec、BusinessConfigChecker、MirrorTransformer；新增ResourceMenuMaterializer/ResourceInstanceRefreshService；复用InteractionTokenService、整机投影及主视图出口；前端BusinessEditor和菜单预览。

交付：

- 严格实现设计§8的resourceMenu字段；平台DSL不进入终端协议。
- manual集合交集、稳定排序、最多5项、明确truncated、合法空态；不做全量浏览分页。
- token冻结业务身份/hash/revision；选择校验最新有效实例，旧token明确失败。
- 资源/元数据/对账事件合并刷新，候选/应用revision、输入变更重算、发布窗口暂停菜单输入、失败补偿。
- 后台场景只更新候选，进入前台时经既有归属机制发布；不修改Agent按钮冻结范围。

完成标准：设备A/B使用同模板不同菜单；空、5、6项；相同标题排序稳定；标题更新不传文件；未完成传输不进菜单；manual升级后旧版本部署保护但不重复显示；同一hash不同业务资源不串元数据；选择旧token失败；刷新中掉线/ACK丢失/元数据再次变化不造成菜单A播放B。场景配额按整机累计且菜单原生按键无冲突。

### T9：真实设备验收与交付记录

**目标**：把代码实现状态推进到真实设备已验收。

在本节补记录：日期、板型、固件版本/提交、平台版本/提交、配置差异（脱敏）、输入资源hash/大小、操作步骤、关键事件/偏移、结果和遗留项。固件的 `scripts/sd_resource_smoke.py` 需从终端仓库取得，本平台仓库目前没有该文件；不得记录为已执行。

最小场景：

| 场景 | 期望与证据 |
| --- | --- |
| 多页清单且generation>INT32_MAX | 使用真实返回generation继续分页，记录固件解析修复证据 |
| 上传中平台遗失记录/重启 | pending_transfer从持久状态发现槽，desired则重新begin，否则abort后确认释放 |
| 图片显示事件丢失/失败替换 | status显示真实当前source/origin/hash/scene，不拿失败请求覆盖旧快照 |
| 相同hash重复播放及取消 | origin区分两次play；status/stop/终态身份正确，reason区分正常取消 |
| 完整/临时资源损坏与清理失败 | progress重校验、坏临时资源abort从零传；unlink失败不假报成功/释放槽 |
| 上传图片/PCM并重复分配 | 完整校验后消费；第二次无重复传输 |
| 传输断线、重启及断电恢复 | 新transferId begin，以返回偏移续传；记录掉电回退，不承诺所有SD卡安全 |
| 缺卡、损坏及重新启动 | 不崩溃，ready最终失效，菜单去除不可执行项；不假定重连会重新挂载 |
| 长PCM校验与录音/网络/本地音频并发 | 下载busy退避；记录8MiB commit/progress耗时、块ACK、查询锁忙的有界busy及并行控制延迟，不伪造固定SLA |
| 两设备菜单及运行中追加/标题更新 | 不重编辑模板；确认前不显示可执行项，元数据不重传 |
| 更新时断线与旧token选择 | 无错资源执行；不确定应用可观察且补偿有结果 |
| 旧部署保护与显式回收 | 新实例成功后释放旧引用；当前引用和打开句柄不会误删 |

真机证据未齐时保持“已实现/部分实现”，不能标已验收。

## 3. 每个任务的交付格式

```text
任务：Tn
状态：待实现/部分实现/已实现/阻塞/已验收
实现：实际文件或提交、接口/配置/迁移变化
验证：执行命令或可重放步骤、结果（未执行必须写明）
限制：尚缺的设备/固件/环境证据与受影响范围
后续：下一任务编号；若约定改变，链接实现设计具体章节
```

本轮仅创建/整理开发文档，未实现平台SD功能，未编译、未运行测试、未执行设备联调。文档链接与目标代码入口另作静态核对，不属于功能验收。
