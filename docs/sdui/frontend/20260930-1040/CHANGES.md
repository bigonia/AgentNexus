# 变更与增量开发计划

> 每个增量**独立可验收**；状态只用仓库约定的五种：`已实现` / `部分实现` / `待实现` / `阻塞` / `延期清理` / `已验收`。
> 依赖列写不动的先不做，避免把待定问题（REQUIREMENTS §4）悄悄定掉。

## 1. 增量总览

| # | 增量 | 层 | 依赖 | 状态 |
| --- | --- | --- | --- | --- |
| 1 | 设备 ↔ 能力 Schema 关联落库，编辑面可读**离线**能力 | 后端 | —（R5 已定） | 已实现 |
| 2 | 动作清单接口 = 平台契约目录 ∪ 已导入设备留存快照并集 | 后端 | 1、Q3、Q4 | 待实现 |
| 3 | 平台内建步骤（`ui.show` / `audio.play`）的清单出口 | 后端 + 前端 | Q1 | 待实现 |
| 4 | 前端：清单读新接口、"部分设备可用"标注、排序 | 前端 | 2、3、Q2、Q5 | 待实现 |
| 5 | 前端：按步骤形态渲染（`ui.show` 的 `ui` + `bind`；`audio.play` 的 `audio` / `text`） | 前端 | 3 | 待实现 |

**为什么从增量 1 开始**：它是 R2 / R5 的共同前提，且**不依赖任何待定问题**——
不管并集怎么取、内建步骤怎么出口，"离线也要读得到这台设备的能力"都必须成立。
增量 2–5 的形态都要等评审（Q1–Q5）落定，先做不会返工。

## 2. 增量 1：设备 ↔ 能力 Schema 关联落库

### 目标

设备离线、平台重启后，编辑面（编译 / 诊断 / 未来的清单）仍能读到"**这台设备声明过什么能力**"。
今天只能在设备**当前在线协商**时读到——`CapabilityRegistryV2.schemaFor(deviceId)` 只读内存协商态，
落库的 `sdui_capability_snapshot` 只在握手时用于判断"要不要重传"（`isKnown`）。

### 改动

1. **落库关联**：新增"设备 → 它声明过的 `(kind, hash)`"的持久化。
   现有 `sdui_device.capabilities_schema_version`（`varchar(64)`，实体未映射）**表达不了 command + ui 两份**，
   因此按 `(device_id, kind)` 建一张小表（V4 迁移，只新增，不改动既有列）。
2. **握手时写入**：协商成功、校验通过后按设备写入/覆盖当前生效的两份 hash（设备线程，无租户上下文）。
3. **读取时回退**：能力读取在内存协商态为空时，用留存的 hash 取回快照并投影成 `DeviceCapabilities`
   （复用现有 `V2CapabilityProjection` / `CapabilitySnapshotStore`，不新造投影）。
   回退只补齐"不知道"，**不得**把失败伪装成"能下发"——`businessAllowed` 等门禁语义不变。

### 验收

- 聚焦单测：协商后关联落库；**模拟进程重启**（清掉内存协商态）后仍能投影出同一份 `DeviceCapabilities`。
- `./mvnw -q '-Dtest=CapabilityRegistryV2Test,V2CapabilitySnapshotAdapterTest,BusinessDiagnosticsServiceTest,CapabilityQueryServiceTest' test`
- `git diff --check`
- 不写共享库：迁移默认禁用（`DB_MIGRATIONS_ENABLED`），验证用一次性库。

### 结果（2026-09-30）

已实现，落在工作树：

| 文件 | 作用 |
| --- | --- |
| `db/migration/V4__device_capability_link.sql` | 新表 `sdui_device_capability_link`，主键 `(device_id, kind)` |
| `capability/persistence/SduiDeviceCapabilityLink` + `...Repository` + `JpaDeviceCapabilityLinkStore` | 关联的实体、仓库与端口实现（幂等覆盖） |
| `capability/contract/DeviceCapabilityLinkPort` | 协议无关的关联端口（字符串 `kind`） |
| `v2/capability/DeviceCapabilityLinkStore` + `V2DeviceCapabilityLinkAdapter` | v2 侧 `SchemaKind` 视图与转换 |
| `v2/capability/CapabilityRegistryV2` | 绑定时写关联；新增 `knownSchemaFor`（协商态优先 + 留存回退，回退仍自证） |
| `v2/capability/CapabilityQueryService` | 新增 `knownSchemaOf`，与下发门禁用的 `schemaOf` 分开 |
| `v2/V2DeviceCapabilityAdapter` | 编辑期读改走 `knownSchemaOf`（编译 / 诊断 / 动作清单可离线） |

证据（本机实跑）：

- `./mvnw -q -DskipTests test-compile` 通过；
- `-Dtest=CapabilityRegistryV2Test,V2CapabilitySnapshotAdapterTest,CapabilityQueryServiceTest,V2SessionBootstrapServiceTest` → **39/39** 通过（含新增 3 项：关联落库、重启后仍可读、篡改快照按"不知道"处理）；
- `-Dtest=BusinessDiagnosticsServiceTest,ActionCatalogServiceTest,SceneCompilerInitialFlowTest,V2CapabilityManagementQueryTest` → **10/10** 通过；
- `git diff --check` 通过。

**未提交**：工作树带着一批在途重构（396 项：173 未跟踪 / 145 修改 / 78 删除），增量 1 的文件与它交织
（例如 `v2/V2DeviceCapabilityAdapter.java` 本身还是未跟踪文件）。只提交增量 1 会让该提交编译不过，
因此先留在工作树，等评审决定提交口径。**不含下发门禁改动**：`schemaFor` 仍是唯一的当前态出口。

### 风险与回滚

- 迁移只新增表，回滚只需回代码、不必回表。
- 若发现"离线读到旧固件能力"会误导用户，增量 2 的清单需带快照时间（本增量先把时间一起存下来）。

## 3. 增量 2：动作清单接口（并集）

- 新增/扩展一个**编辑面**接口（候选：`GET /api/v1/sdui/actions/catalog` 不带设备时的语义，
  或 `/editor/...` 下的新端点——按 Q3 的结论定）。
- 终端动作 = 租户内**已导入设备**留存快照的并集（去重）；每条带"哪些设备声明过"的可用范围。
- 参数说明沿用现有兜底（Q4）：设备 Schema 优先，缺失时补端云契约字段并标 `parametersSource`。
- 验收：两台设备声明不同动作时并集正确、去重正确、范围正确；无设备时只剩平台动作。

## 4. 增量 3：平台内建步骤的出口

- `ui.show` / `audio.play` **不进**动作契约（F9）。为它们提供第二个出口：
  后端给一份"平台内建步骤"静态清单（名称 + 用途 + 专属字段说明），或前端静态表——按 Q1 定。
- 验收：清单里能选到"显示界面 / 播放音频"，且**不**出现在契约目录里。

## 5. 增量 4 / 5：前端

- 增量 4：清单改读新接口；"部分设备可用"标注与排序按 Q2；是否区分平台/设备执行按 Q5。
- 增量 5：选到内建步骤时渲染各自的专属字段（`ui.show` → 界面资源 + 字段绑定；`audio.play` → `audio` / `text`）。

## 6. 变更记录

| 日期 | 增量 | 说明 |
| --- | --- | --- |
| 2026-09-30 | — | 建档；增量计划待评审 |
| 2026-09-30 | 1 | 关联落库 + 离线读取完成，聚焦测试 **49 项**通过；代码留在工作树未提交（在途重构交织） |
