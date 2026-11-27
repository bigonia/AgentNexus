# SD 卡平台实现约定

> **平台改造依据已更新：** 本轮开发先读 [平台简化实现指导](PLATFORM_IMPLEMENTATION_GUIDE.md)。本文中与其冲突的版本、分配、归档、desired/observed 及用户校验设计已被覆盖；终端补充仍须按 [终端确认单](TERMINAL_CONFIRMATION.md) 确认，不代表固件已实现。

日期：2026-10-14。状态：待实现。本文是后续开发的目标约定；“现状”明确标出的部分来自当前工作区代码检查，其余类、表、API 均为待开发。

实施基线已按[平台说明§11](SD_CARD_PLATFORM.md#11-平台咨询结论与最小补齐要求)更新：不新增verify/remount；终端补齐generation、pending_transfer、display status、audio origin_request_id、校验对齐、清理失败反馈及有界查询等待。决定已定，不再退回用户确认；新增字段/命令仍待固件交付与Schema协商，不能当作现有schema v2已实现。

## 1. 代码基线与接入位置

后端继续使用 Java 17 / Spring Boot / PostgreSQL / 现有租户机制，WebSocket 使用 `/ws/sdui/v2`。Java 包里的 `v2` 是现有接入层命名，终端协议是 `lcd085.v3`，两者不能混作版本判断。

| 已有入口（相对 `src/main/java/com/zwbd/agentnexus/sdui/`） | 当前作用 | 本轮改动 |
| --- | --- | --- |
| `v2/capability/TerminalSchemaProjection.java`、`CapabilitySchemaV2.java` | 双 Schema 投影；事件当前取自 `events` | 纳入 `sd_events`，投影 SD 能力；保留原始 Schema/hash，不重写协商输入 |
| `v2/transport/PlatformRequestService.java` | 内部生成 request ID，只等待 result，返回 `Outcome` | 增加可预登记 request ID 的发送入口；SD 完成等待由专门服务处理 |
| `v2/transport/SduiV2MessageRouter.java`、`V2Contexts.EventSink` | 文本事件按名称路由并建立设备租户上下文 | 注册一个 SD EventSink，轻量校验后交给关联器 |
| `v2/transport/DeviceSender.java`、`v2/protocol/BinaryDataType.java` | 控制/二进制统一出口；当前无 `0x41` | 增加资源下行类型及带连接代次校验的发送；沿用连接锁和发送限制 |
| `v2/session/DeviceConnectionRegistry.java` | 在线状态、连接接管、连接 generation | 作为连接授权与旧事件隔离依据 |
| `v2/display/PaletteImageCodec.java`、`v2/audio/AudioConversionService.java` | 索引位打包、音频转换 | 复用可用工具；SDR1 头单独编码，不能把网络帧当 SD 文件 |
| `orchestration/compile/CompilationService.java`、`deploy/DeploymentService.java` | 按设备编译与部署 | 接入资源依赖准备、实例化、部署门禁，保留整机投影语义 |
| `v2/business/DeviceBusinessProjection.java`、`InteractionTokenService.java` | 多业务规则投影与 token | 复用投影/token 链路，增加资源选择映射与 revision 校验 |
| `v2/display/PrimaryViewPublisher.java`、`display/SectionViewResolver.java` | 统一发布和视图归属 | 复用主视图出口，补资源图片快照/恢复能力，避免另建显示通道 |
| `src/main/resources/db/migration/` | Flyway；当前已有 V1–V17 | 领取下一未占用版本；不要预定或覆盖他人的迁移编号 |

现有 artifact 是录音/运行产物，`UiResource` 是业务界面定义；两者都不等同于可部署的 SD 媒体资源，不直接改名复用为新资源库。首次开发应再次核对代码，工作区已有大量其他改动，不能从 Git HEAD 假设现状。

## 2. 模块划分与依赖方向

不建微服务、不加消息中间件。新增一个资源领域和一个 SD 协议适配包，编排仍留在现有编排领域。

```text
sdui/resource/
  catalog/       资源、不可变版本、展示元数据、上传及 SDR1 编码
  device/        分配、存储快照、清单对账、ready 视图
  sync/          持久任务、设备串行调度、重试、显式回收
  contract/      面向其他领域的最小 DTO / 服务契约
sdui/v2/resource/
                 SD 命令、事件关联、0x41 编码、传输状态机、消费适配
sdui/orchestration/resource/
                 固定依赖提取、资源菜单实例化、revision 刷新
sdui/controller/ 新增资源库/设备资源控制器，保持控制器薄层
```

| 模块 | 主要目标类型（可按职责合并小类） | 拥有的数据/状态 | 禁止承担 |
| --- | --- | --- | --- |
| 资源库 | `ResourceCatalogService`、`SdrResourceCodec`、`ResourceContentStore` | 资源/版本、元数据、SDR1 文件 | 设备在线判断、WS、业务部署 |
| 设备资源视图 | `DeviceResourceService`、`ResourceReconcileService` | desired、inventory、快照有效性 | 字节传输、菜单字段生成 |
| 同步调度 | `ResourceSyncService` | 任务、租约、优先级、重试计划 | 解析 JSON 事件、绕过消费准入 |
| SD 接入 | `SdCommandService`、`SdEventAwaiter`、`SdResourceEventSink`、`SdTransferService` | 连接内请求、块确认、传输授权 | 修改业务分配、生成 UI |
| 本地消费 | `SdResourceConsumptionService` | 当前播放请求和结果、资源图片快照 | 私自切换主场景、直接从控制器写 WS |
| 编排扩展 | `ResourceDependencyResolver`、`ResourceMenuMaterializer`、`ResourceInstanceRefreshService` | 固定依赖、候选实例、revision/token 映射 | 自行传文件、把 DSL 发给终端 |

依赖方向：控制器 → 资源/编排应用服务；编排 → `resource.contract`；同步/对账 → SD 接入；SD 接入 → 现有 transport/session。SD EventSink 只更新等待器并投递轻量通知，不反向调用编排，不在 WS 接收线程等待 future、读大文件或跑数据库长事务。

同进程使用 Spring 事件唤醒刷新/调度即可；事件只作为提示。任务表和周期对账保证重启后可恢复，不增加 outbox、Kafka 或通用插件框架。

## 3. 五张表和文件存储

所有表按现有模式隔离租户；唯一键和查询必须含租户范围。业务 ID 使用 UUID，hash 使用小写 64 字符 hex；时间使用现有持久化约定。HTTP/模板字段用 camelCase，wire 字段由适配器转换成协议要求的 snake_case。

| 表（建议名） | 主键/唯一约束 | 最小字段与规则 |
| --- | --- | --- |
| `sdui_resource` | `id`；租户内 ID 唯一 | `tenant_id,type,current_version_id,title,artist,tags,cover_resource_id,metadata_revision,archived,created_at,updated_at`；type 仅 `indexed_image/pcm_s16le`，创建后不变 |
| `sdui_resource_version` | `id`；唯一 `(tenant_id,resource_id,sha256)` | `resource_id,sha256,size,storage_key,technical_metadata,created_at`；完整 SDR1 内容不可变，size 包含 64 字节头 |
| `sdui_device_resource_assignment` | `id`；唯一 `(tenant_id,device_id,resource_id,version_id)` | `source_refs`（JSONB 去重集合）、`desired_revision`；source 为 `manual` 或 `deployment:<id>`；同一版本多来源合并，同一资源不同版本可并存 |
| `sdui_device_storage` | 唯一 `(tenant_id,device_id)` | `state,limits,capacity_bytes,free_bytes,inventory_generation,inventory_items,pending_transfer,connection_generation,observation_revision,verified_at,valid,resource_failures,last_error`；resource_failures保存已发现的hash级失效原因；items 为最多 128 个 `{sha256,type,size}` 的 JSONB 全量快照 |
| `sdui_resource_sync_job` | `id`；同设备/hash 最多一个未结束任务（部分唯一索引） | `tenant_id,device_id,kind,params,sha256,type,size,state,safe_offset,transfer_id,connection_generation,attempt,next_attempt_at,lease_until,last_error,created_at,updated_at`；kind为transfer/reconcile/consume/remove/abort，非传输字段可空，部分唯一索引仅约束transfer |

`inventory_generation` 使用 Java `long`、PostgreSQL `bigint`，限制在 uint32；它与平台的 `connection_generation`、`observation_revision` 完全不同。不能因 generation 未变化就永远跳过重查，换卡/损坏仍需要周期和错误触发的检查。

文件存储第一版使用服务器持久目录，配置键 `sdui.resources.root`，在 `upload-dir` 下隔离子目录；`storage_key` 为服务端生成的租户目录 + hash，不接受客户端路径。相同租户相同 hash 共用同一份 SDR1 文件，业务资源和版本可有多条引用。运行产物不能误删资源文件。

上传先写有界临时文件 → 转换/验证 SDR1 → 计算全文件 SHA-256 → 原子发布到内容路径 → 短事务保存版本并更新 currentVersion。失败清理临时文件；发布成功但数据库失败留下的孤立内容由显式维护清理，不能先删可能已被其他版本引用的文件。首轮不自动删除版本/二进制：归档资源只阻止新选择，已部署固定依赖仍可读取，避免引入跨文件/数据库 GC 事务。

版本/分配约定：

- 改 title/tags 只增加 metadataRevision，不改变 hash/版本，不创建传输任务。
- 替换二进制创建新版本；已有分配保持原 versionId。用户重新分配/升级时才移动 `manual` 来源到新版本，旧部署来源保留到部署退役。
- 固定依赖冻结 `resourceId + versionId + sha256`；不能运行时悄悄追随 currentVersion。
- 分配移除只删除对应来源；无来源的文件成为回收候选，保留在 observed 清单中，不能自动纳入业务集合。
- 动态菜单首轮只读取 `manual` 来源的分配，每个 resourceId 最多一个手动版本；部署固定依赖保留的旧版本不产生重复菜单。
- 两个业务 ID 指向同一 hash 时只传一次，但保留各自元数据与业务身份。

### 3.1 ready 的唯一计算规则

`ready_verified` 是派生状态，不由控制器或多个表各写一份：分配仍存在、能力匹配、存储 `ready`、快照 valid 且属于当前连接、清单中 hash/type/size 精确匹配，或者本连接本轮有效commit/progress/begin-complete证据已合并到快照。仅有 safeOffset==size、任务成功或 result.ok 都不够。

对外状态沿用 `assigned/transferring/ready_verified/unavailable`，另带 reason、observedAt、snapshotValid：

- 有分配但无确认文件：assigned；正在有效传输：transferring。
- 当前确认可用：ready_verified。
- 离线、重连待核验、介质不可用、格式不匹配或已确认消费故障：unavailable，分别返回明确 reason。

已明确出现not_found/读取或校验失败的hash记录在resourceFailures中；普通inventory不重新校验全部文件，不能仅凭它仍列出该hash就清除此故障。已知hash直接以新requestId调用progress重新核验，不增加verify命令；有效complete校验证据或成功消费证据才能解除对应失效。begin/progress本就重算全文件hash，补齐后的begin还须统一校验技术头和完成偏移；普通inventory不能替代该验证。介质级错误则使整个快照失效。

重连/接管/离线立即将快照 valid=false，旧清单可供诊断，不能参与执行集合。全量分页必须先在内存暂存，完成同代次扫描后一次替换；失败保留旧内容但标无效，绝不能用半份清单做删除判断。每次成功全扫推进 observationRevision；complete 合并只允许在本连接已经建立有效全量快照后执行，并推进 revision。任务在途时若仍有全扫，使用 revision 比较拒绝覆盖较新的 complete；最简单实现为同设备串行化对账与传输。

## 4. 跨模块接口约定

以下是职责级 Java 签名，DTO 放 `resource.contract`；实现时补齐异常与空值定义，不暴露 JPA Entity。Future 表示异步，接收线程不得 join/get。

```java
ResourceVersionRef resolveVersion(String resourceId, String versionId);
// 返回 resourceId/versionId/sha256/type/size/metadata/metadataRevision
ResourceSnapshot getSnapshot(String deviceId);
// 返回 connectionGeneration/observationRevision/valid/desired/observed/ready
CompletableFuture<ResourceSnapshot> reconcile(String deviceId);
SyncJobRef ensurePresent(String deviceId, ResourceVersionRef version);
CompletableFuture<PrepareResult> prepareRequired(String deviceId, List<ResourceVersionRef> versions);
CompletableFuture<ConsumeResult> show(String deviceId, ResourceVersionRef version, String sceneId);
CompletableFuture<ConsumeResult> play(String deviceId, ResourceVersionRef version);
MaterializedResourceMenu materialize(ResourceMenuSpec spec, ResourceSnapshot snapshot);
```

`ensurePresent` 必须检查分配/部署保护来源；重复调用返回同一活动 job，不能生成并行传输。`prepareRequired` 完成必须再次检查资源证据、desiredRevision、连接与存储有效性，返回明确的缺失/失败项；离线或超时不能当成功。

`ConsumeResult` 区分 accepted、confirmed、failed、unknown、superseded，带requestId/originRequestId/hash/state/reason/error；unknown 不是终端 wire 状态。播放任务可长期处于 accepted，返回 jobId 给管理端轮询；不能让 HTTP 一直等待一首音频播完。

## 5. SD 请求、事件与块确认

### 5.1 先关联，再发送

现有 PlatformRequestService 的 Future 只代表 result，不能用于宣称资源传输/消费完成。扩展其内部结构为可先准备后发送：

```java
PreparedRequest prepare(String deviceId, String name, Object body, long timeoutMs);
// 生成 requestId，捕获 connectionGeneration，暴露 resultFuture；此时未发送
boolean dispatch(PreparedRequest request);
// 检查同一连接代次并登记 result 等待，然后发送
```

SD 命令调用顺序：prepare → 按 requestId/generation 注册事件等待 → dispatch → 分别处理 result 和事件 → 清理两个等待。已有其他调用点统一委托这条实现，不复制第二套发送器；可以直接调整现有接口，不需要为兼容保留旧实现。

- 查询/命令事件关联键：`deviceId + connectionGeneration + requestId`，另校验事件类型与 sha256（若有）。事件可先于 result；先缓存事件，只有result成功且证据事件有效才完成成功操作。generation_changed是例外的失败诊断：result为false，事件只有request_id/generation，关联器须保留该诊断并安排重扫，不能按普通清单解析或把它当成功。
- 块确认键：`deviceId + connectionGeneration + transferId + sha256`，request_id 为空；同时只登记一个预期块末尾 offset。精确匹配本块预期偏移才推进；重复旧确认不推进，超前/越界确认触发 progress 查询。
- progress/commit 可返回全零 transferId，只按请求 ID/hash 关联，不能拿它替换当前 begin 授权。
- 超时、result失败、断线、连接接管、任务取消都撤销业务等待；generation_changed的诊断事件允许在有界窗口内关联/消费后清理，不因失败result先到而丢失重扫信息；旧连接事件即使 hash 相同也丢弃。result 等待也必须受连接代次保护。
- 事件sink注册 `storage.status/resource.inventory/resource.transfer.state/display.resource.state/audio.resource.state`，不能与现有sink重复注册。图片/音频查询的request_id只关联查询；origin_request_id用来证明状态属于原show/play，不能用它代替查询请求的关联键。
- 无 body 命令调用时传 Java null，让 EnvelopeCodec 省略字段；inventory 显式发送对象。

### 5.2 能力门禁与分页阻塞

Schema投影合并 `events` 与 `sd_events` 并去重；按操作检查对应命令/事件与版本，不仅判断板型或某个旧hash。schema v2是当前基线，终端补齐时须提升command schema版本，具体版本以交付为准，不硬编码一个尚未交付的版本号。首轮可靠接入要求pending_transfer、display.resource.status、音频origin_request_id、校验/清理/有界等待修正已交付；字段和命令按协商后的Schema启用，行为修正按固件交付证据验收。缺少必需能力明确阻塞相应操作，不增加旧版本兼容通道。文件传输要求begin/progress/commit/abort，图片要求show/status，音频要求play/stop/status及会话身份。storage查询确认supported、state、实际limits与pending_transfer；字段缺失或busy不等于null。

清单首请求 `generation=0,start=0,limit=8`；后续使用返回 generation/next，直到 next=-1。检查 generation uint32、游标前进、总数不超 limits、hash/type/size、重复 hash 和连接代次。generation_changed 丢弃本轮暂存后从头查；连续变化最多重新扫描 3 次，本轮失败后标 invalid 并退避。

协议记录的固件 uint32 解析缺陷仍是外部阻塞：未取得修复证据时，高位 generation 的后续页可能 invalid_request。遇到它返回平台诊断 `inventory_generation_unsupported` 并停止依赖可靠全量清单的上线操作；不能每页传 0 或把第一页当全量。编码、单资源传输模拟验证等不受影响的任务可以先完成。

### 5.3 传输算法

1. 本连接 device.ready → 确认能力 → storage ready → 建立有效全量清单。若精确命中已完成资源，结束任务。
2. 获取单设备传输租约；生成16字节随机transferId（32小写hex），begin完整SDR1的hash/type/size。receiving使用返回safeOffset；complete直接确认为完成，统一修正后的safeOffset应等于总大小。旧schema v2去重begin曾返回0，这是已知现状，不作为新交付的验收标准；完成证据始终是有效complete。
3. 从文件 safeOffset 流式读取 `min(4096,设备maxChunkBytes,发送上限减23)` 字节。safeOffset 无需块对齐，只校验 0≤offset≤size。
4. 编码 0x41：DeviceSender 添加类型字节；资源 payload 为 transferId 原始16字节 + offset LE32 + length LE16 + 数据，避免重复添加 0x41。它是普通可靠下行类型，不能复用 Canvas“仅保留最新帧”的队列。
5. 先登记块等待，再带 expectedConnectionGeneration 发送。等待本块 receiving 安全偏移，再持久化已确认进度，发送下一块。传输不能锁住设备整个 WS 控制通道。
6. 块事件失败/超时，停止发块；新 requestId progress 获取可信偏移。允许查询确认回退，也允许查询发现块已落盘；不使用 error.safe_offset 或数据库旧 offset 决定续传。
7. 最后一个块确认 → commit → complete。若 commit 事件丢失，用新 requestId progress 查询；receiving 且 offset=size 时可重新 commit，只有 complete 才结束为 succeeded。
8. 断线终止连接内等待；任务转 waiting，重连后重新握手/对账，再以新 transferId begin。进度数据库只用于展示，恢复 offset 永远来自终端。

同连接 begin 响应丢失时以相同 transferId 重发 begin，换新 requestId；同一授权仍活动时不得换 ID。重连后才换 transferId。遇busy或平台遗失记录时查询storage.pending_transfer，使用持久恢复的sha256/type/size/safe_offset识别唯一临时槽，不依赖当前连接内授权。若该内容仍是本设备desired则重新begin恢复，平台记录的文件身份必须匹配；否则在本平台管理的设备资源同步流程中显式abort并确认清理，再启动目标传输，不再要求用户重复确认这一常规恢复。查询busy/失败时退避，不能把未知当空槽；pending_transfer发现槽并不授权写块。

### 5.4 调度、重试与恢复

job 状态：`queued → running → succeeded`；running 可转 waiting/failed/cancelled，waiting 到期回 queued。阶段（begin/block/commit）单独记录，避免引入几十个公开状态。取消请求只有在确认abort成功、槽已释放或complete已确认后结束；断线取消保留待清理标记，重连处理，不能仅删平台行。

单进程设备串行队列 + 数据库租约即可。队列串行的是会改变资源快照/部署的协调操作；音频播放在接受后释放协调队列，终态异步跟踪，stop及实时控制必须随时可调度。进程崩溃后租约到期，恢复任务先查询实际状态；首轮只支持单平台实例控制设备，同一设备的对账、传输和实例应用统一串行调度，不能同时跑两个协调器。数据库事务不跨 WS 等待。

配置前缀 `sdui.resources`：root、blockAckTimeoutMs（默认5000）、stateTimeoutMs（默认30000）、reconcileIntervalMs（默认60000）、maxRecoveryAttempts（默认5）、leaseMs（默认60000）。运行中续租，长音频校验可独立调大 stateTimeout；这些是平台默认值，不是固件保证。

| 结果/错误 | 策略 |
| --- | --- |
| busy、queue_full | 暂停，用1/2/4/8/最多30秒退避，达到恢复上限转 failed；不抢停用户音频来下载 |
| 事件超时、连接断开 | 结果 unknown，进度查询/重连重新 begin 后再决定；不盲发下一块 |
| storage_unavailable、storage_io_failed | 快照失效，对账；本轮任务失败，介质恢复后可显式重试 |
| resource_limit | 查空间/数量，返回明确原因；只允许显式回收，不自动 LRU |
| hash_mismatch、invalid_resource | 临时资源commit失败先abort，确认清理后从零上传，不能仅begin保留坏前缀；格式非法先重建SDR1/hash。完整资源先progress核验，确认损坏若仍存在则remove后重传，尊重使用中引用/句柄 |
| not_found、display_failed、playback_failed | 先禁用对应资源证据并对账，刷新受影响菜单；不静默改用网络播放 |
| invalid_request、能力缺失 | 开发/契约错误，停止自动重试，保留诊断 |
| resource_in_use | 回收延期，不能靠不断重试或自动停止用户播放强删 |

abort/remove真实清理失败应返回storage_io_failed并保留槽/待清理状态；当前schema v2的abort曾忽略unlink错误，不能把旧实现ok:true当作可靠清理证据。补齐交付需要检查数据文件及描述文件清理结果。

终端同步查询采用有界锁等待，超时返回busy，pending_transfer只读取受同步保护的安全进度，不等待整文件hash；取不到不能伪造null。平台对busy有界退避，禁止以高频progress触发反复8MiB重算。介质不可用处理后维持重启恢复，不加remount，WS重连不等于存储恢复。

成功推进块后重置连续恢复次数；任务仍应有可配置总期限，避免持续繁忙或反复断线造成永不结束。日志记录 device/job/request/transfer/hash/offset/state/error，不能包含原始音频或上传内容。

## 6. 本地消费与显式回收

播放、停止、显示继续通过现有运行准入/显示归属机制，资源接入不能绕过它们。播放前检查分配、ready 证据和音频来源：本地/网络互斥，切来源必须显式 stop 原来源；同步任务遇播放/录音只暂停。新本地play可替换旧本地play，旧平台等待标superseded，不假定必达stopped。音频origin_request_id取被接受的play请求ID，play/status/stop/终态都携带；查询request_id仍为本次查询ID。相同hash重复播放必须按origin_request_id区分。status只保存当前/最近会话，身份不符不能证明旧播放完成。正常取消用reason（replaced/requested/capture/disconnected），error只表示错误；终端尽力发送取消事件，不要求历史补发。设备重启可idle且origin为空。

显示使用 `display.resource.show`，带 scene_id 时必须属于获准场景，并等待 displayed。将“SD hash 图片”作为显示快照的一种来源接入 DisplaySessionService/SectionViewResolver，返回主场景时可以正确恢复；不能显示成功后仍保留上一次网络图片快照。

displayed事件丢失后先调用补齐的display.resource.status（省略body），复用display.resource.state；校验origin_request_id、source、sha256、实际scene_id和state是否属于原show及期望视图，匹配才确认当前显示。source取local_resource/template/image/canvas/system/none，快照state为displayed/none；非本地资源视图时资源身份为空。失败的替换show不能覆盖之前实际成功显示的快照，模板/网络图片/Canvas/系统替换应清除旧本地身份。查询只说明当前视图，不证明已被覆盖的历史show；不匹配时保留unknown/superseded，再经场景准入决定重发。新ID重发show会重新显示并可能切场景，不能称完全幂等；不为重试创建新场景。播放终态丢失后查询audio status，以origin_request_id归因；无法归因仍是unknown，不引入播放历史服务。

回收是显式的 `remove`：先确认没有任何 manual、活跃/准备中部署来源、候选实例或运行引用；有业务引用返回冲突。调用成功后对账再更新空间。即使终端没有打开文件句柄，也不能删除平台仍保护的固定依赖；无 pin 命令可代替此检查。unknown 回收用新 ID 重发幂等 remove 并对账。

## 7. HTTP 与前端最小闭环

前缀 `/api/v1/sdui`，沿用现有认证、返回包装、分页及错误处理。以下是新增目标 API，不是现状；控制器不能接收任意 wire JSON 绕过领域约束。

| 接口 | 输入/返回约定 |
| --- | --- |
| `POST /resources` | multipart：file + type + title + 可选转换参数；返回 resource 与 version；首轮直接上传合法 `.sdr`，或明确转换的 PNG/JPEG、WAV/MP3 输入 |
| `GET /resources`、`GET /resources/{id}` | 平台资源库/版本信息；库列表只显示未归档资源 |
| `PATCH /resources/{id}` | 仅展示元数据，带 expectedMetadataRevision 防覆盖 |
| `POST /resources/{id}/versions` | multipart 替换内容；返回不可变 version，不自动迁移已有分配 |
| `POST /resources/{id}/archive` | 归档后不可新分配，不影响已冻结版本 |
| `PUT /devices/{id}/resources/{resourceId}` | `{versionId}` 设置手动分配，幂等；返回分配与 jobId（如需同步） |
| `DELETE /devices/{id}/resources/{resourceId}` | 只取消 manual 来源，不删设备文件，不动部署来源 |
| `GET /devices/{id}/resources` | storage + desired/observed/ready + reason/observedAt/snapshotValid + 当前任务；未知 hash 只显示技术信息 |
| `POST /devices/{id}/resources/reconcile`、`POST /devices/{id}/resources/sync` | 异步操作，返回 jobId；不能用 HTTP 200 代表终端已完成 |
| `GET /resource-jobs/{jobId}`、`POST /resource-jobs/{jobId}/cancel`、`POST /resource-jobs/{jobId}/retry` | 返回状态、进度、错误、可重试原因；重试保持同设备/hash任务去重 |
| `POST /devices/{id}/resources/{resourceId}/consume` | `{versionId,operation:show或play,sceneId?}`；返回 operation/jobId 与 accepted 状态；按执行结果更新任务 |
| `POST /devices/{id}/resources/audio/stop` | 停当前本地音频；不能误停网络来源而不提示 |
| `POST /devices/{id}/resources/remove` | `{sha256}`；显式删除无保护完成资源；未知资源也需授权并满足保护检查 |
| `POST /devices/{id}/resources/abort` | `{sha256}`；显式清理已知或经管理端确认的未完成传输；先协调对应任务取消 |

同步、对账和消费复用同一 job 查询 DTO；如需区分操作，在 job 表增加 kind 和参数，传输部分唯一索引仅约束 transfer kind，不额外建立一套管理任务框架。

转换约定：默认图片128×128、4bpp，等比缩放居中留黑，透明像素先合成黑底；显式参数仅允许16/32/64/128和1/2/4bpp，调色板量化后写LE RGB565，索引MSB优先。音频走受控转换器输出22050Hz/mono/s16le再包头，检查非空偶数字节与最终8MiB限制。外部转换命令使用参数数组与超时，缺转换器应明确失败。裸 PCM 只允许内部转换接口，不按扩展名猜采样率。原 `.sdr` 上传完整校验且不二次包头，type 必须匹配。首轮可以先交付 `.sdr` 闭环，T6 前补齐常见素材转换。

前端仓库：`/Users/nazaria/Public/src/ai-database-front`。新增 `src/api/sdui-resources.ts`、`src/types/sdui-resource.ts`，资源库页放 `src/views/sdui/resource/ResourceLibrary.vue`；设备资源面板放现有 `terminal/components/` 并接入 TerminalDetail.vue。调试工作台只增加复用这些 API 的 SD 面板，不能在前端实现块传输。业务编辑器在 T8 增加结构化资源菜单配置，不提供任意表达式输入。页面显示“已接受/传输中/已校验/失败”等真实状态，离线清单必须标过期。

## 8. 固定依赖、动态菜单与实例刷新

### 8.1 固定依赖与部署门禁

业务固定资源引用使用 `{resourceId,versionId}`，只在明确的资源动作参数/图片字段中解析，不能扫描任意字符串寻找 hash。编译时检查版本/type/schema，冻结完整依赖清单写入现有部署快照；部署来源保护先建立，再同步资源。

现有同步安装等待不适合大文件：资源准备必须成为可查询的异步阶段，prepareRequired 未完成时不持有部署长事务/现有设备安装锁。用 expectedRevision/短期安装租约保证真正应用时部署仍有效；资源准备期间旧部署继续运行。前端展示 preparingResources，准备完成后再进入已有 runtime.apply。

新业务固定必需依赖未 ready 时不激活；动态集合允许为空。只有新实例完成应用，才释放被替换部署的资源来源。中途失败保留保护并记录待补偿，不能把此前 appliedConfig 原样当作设备当前真实状态。

### 8.2 首版资源菜单结构

扩展现有 `UiResource`，增加结构化可选 `resourceMenu` 字段，codec、校验器、镜像转换、编辑器和导出一起更新。无此字段的 UI 沿用普通静态字段含义；动态配置只能用于 `menu_section`，与手写 items/token 字段互斥。

```json
{
  "key": "local_audio",
  "owner": "local",
  "template": "menu_section",
  "fields": {"title": "本地音频"},
  "resourceMenu": {
    "type": "pcm_s16le",
    "tagsAll": ["music"],
    "labelField": "title",
    "sort": "titleAsc",
    "limit": 5,
    "emptyText": "暂无可用音频",
    "onSelect": "play"
  }
}
```

以上是平台业务 JSON，终端只收到实际 UI Schema 合法的 section 字段和 token。首轮 query 固定为“目标设备 manual 分配 ∩ 当前 ready ∩ tagsAll”，标签只能精确匹配，labelField 仅 title，sort 仅 titleAsc（按标准化标题排序，resourceId 作稳定次序）；type 与 onSelect 必须匹配（图片show/音频play）。拒绝任意 `$item` 表达式、脚本和自定义查询。

每页最多5项，首轮只有单页：结果超过5项时取排序前5，预览/管理端返回 total 与 truncated 并明确提示；如业务要求完整浏览全部资源，必须另做平台分页任务，不能声称当前支持。空集合编译为既有文本空态，不产生可执行 token。标题长度和字符能力由现有 UI Schema 校验，不能靠截断无效 JSON 适配。

每个菜单 token 映射冻结 `{deviceId,deploymentId,uiKey,instanceRevision,resourceId,versionId,sha256,operation}`，选中后经现有平台 interaction 入口校验设备、部署、revision、分配与ready，再调用消费服务；不能重新按当前位置或 currentVersion 解析歌曲。旧 token 返回 stale_resource_menu 并安排刷新，不能播放错资源。菜单原生 PLUS/PWR 键不能再重复绑规则，每资源不生成一条scene/物理绑定。

### 8.3 同一份快照与可恢复刷新

刷新触发：分配变化、传输 complete、元数据变化、完整对账差异、消费失效、重连。200ms 合并同设备变更，实例 fingerprint 使用模板、分配、就绪hash、展示元数据和schema；未变化不重发。后台场景只更新候选实例，不能夺取当前场景屏幕。

实例输入冻结 `connectionGeneration + observationRevision + desiredRevision + metadataRevision集合 + 模板revision`；发布前若任一输入已变，丢弃候选重算。每设备串行执行资源准备、对账与实例应用。

发布流程：冻结输入 → 生成候选 UI/token（pending，暂不可执行）→ 通过已有整机规则投影和主视图发布链路串行下发 → 所需 ACK 全部成功 → 事务提升 appliedRevision、激活新 token、撤销旧 token → 释放旧保护引用。发布窗口把该菜单输入暂时标 updating 并拒绝，不能让新 UI 触发旧映射。平台 revision 不作为不存在的终端命令发送。

超时或中途失败时设备可能已部分应用：暂停对应菜单执行，标应用 unknown/failed，保留新旧引用，撤销候选 token，安排重发最后确认的完整投影；若重发成功再恢复，失败则保持不可执行并显示诊断。只有获得确定成功证据才能标 applied，不能承诺设备原子回滚。后台菜单更新不得改变主场景顺序或覆盖 Agent 展示。

容量仍按当前协商能力与已有场景预算校验：scene≤8、每scene绑定≤16、每绑定响应≤4、menu≤5；整机预算需要包括其他业务和导航，不能只统计本次菜单。
