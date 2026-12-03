# 离线录音与公共校时：平台接入指导

> 实施更新：用户已授权“开始实现”，双方源码已落地，状态为已实现待合并。平台编译、5项专项测试通过，终端未构建/设备验证。

日期：2026-12-03。状态：双方源码已实现待合并。终端源码为lcd085.v3 / Command Schema14 / UI Schema8，尚未构建部署或联调。不做旧通道兼容；保留实时录音作为独立业务模式。

## 唯一协议来源与启用条件

终端字段、事件、错误、二进制布局以以下两份文件为准，平台不维护第二套字段定义：

- [本地录音与反向读取契约](../../../../SDUI-ESP32-S3/docs/modules/audio/LOCAL_RECORDING_CONTRACT.md)。
- [校时、同步灯效与时钟UI契约](../../../../SDUI-ESP32-S3/docs/contracts/TIME_SYNC_CONTRACT.md)。

链接按两个仓库为同级目录解析。接入仍走Schema分窗获取、hash校验、schemas.ready/device.ready。目标能力块是local_recording、time_service、rgb_sync；未声明不得调用。Schema14已在终端源码声明，仍需用户构建部署；不能仅修改平台版本判断就启用。

## 平台模块落点

| 现有位置 | 本轮调整 |
| --- | --- |
| v2/protocol/V2Names、BinaryDataType、二进制分发 | 注册新增命令事件和仅终端上行的0x42，严格校验ID/长度/范围 |
| transport/sink/AudioLifecycleEventSink | 按mode分派；local事件不能启动实时AudioStreamService、等待0x11或进入实时断流超时 |
| audio/ManualRecordingService、编排audio.record执行器 | 请求显式mode；local停止返回recording_id及整理状态，不同步等待长文件下载或立刻返回可供STT的artifact |
| AudioConnectionLifecycleListener | 实时流照常按断联归档；持久本地录音标记连接未知，不能因断联判录音失败 |
| resource/sync与v2/resource | 增加读取会话/下载任务；复用有界队列、租户作用域和连接generation校验，不把下发任务方向硬改为双向 |
| SdInventoryReconciler | 普通资源128项保持其范围；录音使用独立分页对账，禁止把数百段塞进普通资源snapshot |
| artifact与处理任务 | 校验后的段按顺序构建平台音频artifact；转写/摘要独立任务，重试重用平台文件 |
| 会话bootstrap与RGB服务 | ready后触发校时；新时间样本短路径处理；同步效果实例持久化并逐设备记录执行状态 |

表中改动已经落入源码；现有实时录音和自动处理流程仍保留各自业务用途。前端如后续实施，提供录音状态、下载进度、partial原因和重试/删除入口；不把新增UI当本次交付。

## 持久模型与事务边界

建议新增以下逻辑实体，实际表名见V57迁移；不要把运行中记录仅放ConcurrentMap：

| 实体/唯一键 | 内容 |
| --- | --- |
| Recording / tenant+device+recording_id | context、终端revision、录音状态、开始UTC及质量、采样数、完整性、连接观察时间 |
| RecordingSegment / Recording+index | sha256、SDR1总大小、采样起点/数量；已发布段不可变，不一致视为协议/存储故障 |
| RecordingDownload / Segment | queued/receiving/verified/failed、durable_offset、临时文件标识、重试原因；transfer_id随连接变化 |
| RecordingReceipt / Segment+sha256 | 校验完成的持久文件身份、接收完成时间；唯一约束防重复归档 |
| RecordingProcessing / Recording+处理版本 | queued/running/succeeded/failed、artifact与结果引用；不得混入终端录音状态 |
| RgbSyncEffect / tenant+effect_id | revision、effect参数、原始start/stop、目标设备、期望状态；另存每设备观察状态 |

context不构成授权；设备身份来自已认证连接，租户来自服务端设备归属。异步任务显式恢复租户作用域。解绑或归属变化停止旧租户新读取，不将录音转交新用户；已归档文件按平台既有归属处理。平台文件路径自行生成，禁止设备字段直接拼接路径。

文件与DB无法假定同一事务：先写临时文件并同步数据，再持久保存durable_offset；崩溃后文件长于账本则截回确认位置，短于账本则回退到实际可验证前缀或重下，不能宣称账本偏移全都存在。完成时校验SDR1/长度/hash，持久发布文件，再幂等写receipt并标verified，最后发送终端commit。发布后DB提交失败的孤儿文件按唯一任务身份恢复，不能每重试创建一份artifact。

## 录音接入顺序

1. start前先持久建立recording_id及业务context，发送mode=local。接受结果与started分别处理；超时先status，不新建ID重录。设备本地发起通过事件/重连目录补建记录。
2. stopped只更新finalizing；audio.recording.state或status取得终态后分页拉段。按revision拒绝旧事件覆盖新状态，同revision字段矛盾记录故障并查询。事件可先于请求结果到达。
3. 从segments校验连续index、sample_offset、采样总数与大小；尾段的hash仅在发布后可用。partial允许保存有效内容并展示原因，不能标完整。首轮只对终态录音下载。
4. 用户触发下载，持久排队；每设备一个读取会话。begin返回后逐块chunk，验证当前连接generation/transfer_id/offset/length，流式落盘；持久数据及偏移后ack。单段不加载进byte[]，整场更不能进内存。
5. 最后一块ack成功后，全文件校验并写receipt，再commit；确认丢失status，断联按本地账本用新transfer_id恢复。旧连接结果不得更新当前任务。
6. 按段号抽取每段64字节头后的PCM，验证采样偏移后有界拼接/流式转WAV；不能把多个SDR1文件原样连接当PCM。保存整场artifact或可重用的有序段manifest，再启动STT/摘要。处理供应商大小/时长限制在平台分批，不要求设备重录。
7. 下载完成保留终端录音，明确单独删除。平台删除终端前检查是否正在下载；不得调用resource.remove逐个破坏关联。设备remove成功不删除已有平台artifact。

重连完成ready后，从头分页recording.list，幂等合并；目录遍历非一致快照，定期完整重扫并对活动记录单独status。终端未声明墓碑：一次目录缺失不能直接判删除，以具体status返回not_found确认本地不存在，保留平台历史记录。终端资源在平台确认前被用户删除时，下载显示source_missing，不伪造已接收。

## 校时与同步灯效接入顺序

平台增加TimeSyncService，在发送/接收边界取四时间戳所需数据，绕过长业务任务队列；用单调时长排除宿主机墙钟跳变。按契约最多3次采样选最小RTT，time.adjust后读取time.status确认。首次ready、重连、在线5分钟执行；错误30秒后重试。配置platform_clock_error_ms并接入宿主机时间健康来源，未知时不宣称可同步。

同步效果流程：先部署/校验资源，检查设备时间质量，再持久保存同一effect_id/revision/未来起点，然后逐设备发set。默认提前2秒、允许部分成功，逐设备展示scheduled/running/failed；不承诺原子启动。重连先查询，校时后按原起点恢复仍有效效果，使用同revision同参数重发；需要替换时增加revision。取消先持久化期望stopped，后发送匹配ID/version的stop，防止自动恢复误复活。

平台不逐帧推RGB，也不逐秒推时钟页面。时钟页面使用受控Lua时间接口和本地tick，配置固定时区偏移；未同步显示占位，过期显示质量提示。校时不是离线录音的准入条件，录音时长始终由采样数计算。

## 实施顺序与验收清单

先实现目标Schema和基础分派、时间采样；并行于常规开发顺序推进录音持久目录和双向资源读取，再接平台下载/归档/业务处理，最后接同步灯效与Lua时钟。所有新增能力上线前，必须双方使用同一目标契约，不回退旧字段猜测。

联调应覆盖：重复start/stop、事件先于结果/丢失、断线继续录音、两分钟边界连续性、8小时240段目录、满卡/慢卡/重启、坏hash、块重发、最终确认丢失、平台重启恢复、下载中删除和跨租户隔离；校时覆盖高RTT、过期/错boot样本、宿主机跳时、双设备长时相位、迟到追相、断联过期停止、重连恢复、版本乱序和页面卸载注销tick。

本次验证仅文档内容、JSON示例、链接与差异检查；未编译、未跑测试、未刷机、未连接真实平台或设备。协议目标值不构成性能/掉电安全实测结论。

## 本轮可调用的HTTP入口

统一前缀`/api/v1/sdui/devices/{deviceId}`，沿用现有平台认证与设备归属检查。

| 方法和路径 | 用途 |
| --- | --- |
| POST /recordings | body `{recordingId:UUID,context?:string}`，幂等发起local录音；ID由调用者生成并保留 |
| GET /recordings?after=&limit=20 | 查询平台持久记录；limit1..100 |
| POST /recordings/refresh | 异步从终端目录对账 |
| GET /recordings/{id} | 平台录音快照及downloadState/error |
| POST /recordings/{id}/refresh | 查询终端当前状态并合并 |
| POST /recordings/{id}/stop | 仅停止该录音 |
| POST /recordings/{id}/download | 排队下载，重试复用已持久前缀和已验证段 |
| GET /recordings/{id}/audio | 下载已归档WAV，超4GiB使用RF64；不加载整场进内存 |
| POST /recordings/{id}/archive | 幂等登记并持有音频artifact，返回`audio:{type:"audio",artifactId}`，供现有STT/业务处理步骤使用 |
| DELETE /recordings/{id}/source | 显式删除设备副本，平台文件保留；下载期间拒绝删除 |
| GET /time、POST /time/sync | 查询设备时间质量、触发校时 |
| PUT /rgb-sync | body直接使用终端sync.set的业务字段，平台保存期望实例后下发 |
| GET /rgb-sync、GET /rgb-sync/desired | 分别查询设备实际状态、平台持久期望状态 |
| POST /rgb-sync/stop | body `{effectId,revision}`，先保存取消状态再下发 |

处理步骤与录音分离：本轮不自动发起STT/摘要；archive产物可交现有处理任务。供应商长音频限制仍由调用方处理流程控制。无新增前端界面，时钟用Lua页面部署。

## 启用与运维

1. 部署平台时由现有Flyway流程应用`V57__local_recordings_and_rgb_sync.sql`，新增录音、段、设备租约、初始归属和同步效果表；此次未连接数据库执行迁移。
2. 用户按终端仓库约定构建/部署14/8固件；平台现在要求Command Schema14，不兼容保留13通道。未部署固件的终端不能按14接入。
3. 配置`sdui.time.platform-clock-error-ms`（环境变量`SDUI_PLATFORM_CLOCK_ERROR_MS`），默认-1表示未声明可信时钟预算，不发送有效校时。运维确认宿主机时钟校准后填入实际误差预算，例如5毫秒；该配置不替代NTP/宿主机健康监控。采样内墙钟跳变会废弃样本并停止同步效果，等待重新部署。
4. 平台录音根目录默认`./upload-dir/local-recordings`，可通过`sdui.audio.local-recording-directory`配置。数据库和该目录必须一同保留；多实例需共享持久卷，文件锁与DB设备租约共同防止并发写入。录音文件不会因为转写成功自动清理。
5. ready后自动对账、校时，在线低频补校；下载中的平台重启通过DB进度恢复。已归档文件可离线读取。首次归属会被持久记录；换主人后未知本地录音隔离，旧用户已知身份不能自动转交，新用户显式创建的新录音仍可接入。

## 本轮验证

- `./mvnw -DskipTests compile`：通过。
- `./mvnw -Dtest=LocalRecordingProtocolTest,DeviceTimeProtocolTest test`：5项通过，覆盖旧连接/偏移/长度拒绝、SDR1损坏、保留字段及校时时间戳计算/异常样本。
- 终端源码做C语法树检查（展开cJSON遍历形状、排除预处理Schema拼接），两板型生成Schema JSON检查及文档链接/差异检查；这不是ESP-IDF编译或硬件验证。
- 未运行完整测试、DB迁移集成测试、终端构建、刷机、长录音、双设备时序或真实平台联调。此前验收清单仍是待联调项目。
