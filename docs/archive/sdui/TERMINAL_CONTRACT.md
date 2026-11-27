# LCD_085 端云契约基线与开发前确认

> 目的：先确定哪些信息已经有效、哪些材料存在冲突、还缺哪些输入。只有“必须裁决”项会阻塞正式开发。  
> 基线日期：2026-09-20。**材料更新：2026-09-21**（见下）。
>
> **2026-10-10 调整**：本文件保留历史 v2 消息形态，当前终端的具体动作和 binding step 以实际 v3 Schema 为准。多业务是平台在线包装，使用 `business.scenes.replace` 下发整机投影；实例级请求不属于本次采用的终端契约。实现说明见[当前部署运行台账](../../sdui/2026-10-10/IMPLEMENTATION_STATUS.md)。

> ⚠ **裁决记录（2026-09-21）**：已确认 [终端接入指南 `lcd085.v2`](../../terminal-interaction/lcd085/README.md) 与
> [模拟脚本](../../terminal-interaction/lcd085/lcd085_platform_simulator.py) 为终端权威输入。据此 **C1–C4 全部裁决**、
> **M1、M2 已提供**；仅 **M3**（生产认证）仍开放，且只阻塞生产接入。
> 平台的编译目标固定为 `business.scenes.replace` + 双 Schema 协商；**平台不再依赖 `audio.abort`**。
> 开发启动条件（§6）已全部满足。

## 1. 信息来源与采用规则

| 优先级 | 来源 | 用途 |
| ---: | --- | --- |
| 1 | [terminal/lcd085_platform_simulator.py](../../terminal-interaction/lcd085/lcd085_platform_simulator.py) | 可执行的线协议样例；明确报文名称、字段和 Binary 形态 |
| 2 | [terminal/README.md](../../terminal-interaction/lcd085/README.md)（《LCD_085 平台接入指南 lcd085.v2》） | 完整接入语义、能力边界和容量限制 |
| 3 | [terminal/lcd085_dev_server.py](../../terminal-interaction/lcd085/lcd085_dev_server.py) | 模拟平台的开发服务器，用于固件侧验证 |
| 4 | 归档的交互、系统边界、UI、协议设计文档（`archive/2026-09-20-pre-consolidation/`） | 解释设计意图和职责边界 |
| 5 | 当前 Java 平台实现 | 只说明平台现状，不反向定义终端协议 |

采用原则：脚本已经明确且其他材料没有冲突的内容，直接作为开发契约，不再询问终端。材料互相冲突时只确认“最终以哪一种为准”。脚本没有模拟硬件效果不代表协议未定义，应列入真机验收而不是协议确认。

## 2. 已有有效信息

### 2.1 连接与控制消息

- 终端连接平台配置的完整 WebSocket URL，并追加 query 参数 `deviceId=<MAC>`。
- 生产环境使用 WSS；反向代理必须透传 Upgrade，不做 HTTP 重定向，长连接超时建议至少一小时。
- 连接后终端主动发送无 `id` 的 `device.hello` Event；平台在 hello 和 Schema 协商完成前不得下发业务状态。
- 平台请求：`{ "id": "...", "name": "...", "body": {} }`。
- 终端结果：`{ "id": "...", "ok": true, "error": "..." }`。
- 终端事件：`{ "name": "...", "body": {} }`。
- 同连接的请求 `id` 唯一；主动事件不能当作请求结果。
- **信封非法（`id` 缺失或超长、`name` 非字符串）时终端直接丢弃、不返回任何 result**，平台侧只能按超时处理。
  因此平台必须保证 `id`（1–63 字节）与 `name` 合法，并把"超时"视为可能是信封问题的信号。
- 重连是新会话。平台替换旧连接，重建流生命周期，并重新投影期望业务状态和主视图。

WebSocket 的具体 URL path 由平台部署决定，不属于终端 wire 协议；AgentNexus 计划使用 `/ws/sdui/v2`。

### 2.2 Binary 数据面

Binary 形态由样例脚本明确为：

```text
[1 byte 类型][payload]
```

没有额外 magic、version、length、CRC 或 sequence 通用帧头；完整消息长度由 WebSocket 提供。

| 首 byte | 方向 | payload | 前置条件 |
| ---: | --- | --- | --- |
| `0x11` | 终端 → 平台 | 录音裸 PCM | 本地规则已启动录音 |
| `0x12` | 平台 → 终端 | 播放裸 PCM | `audio.start(direction=download)` 成功 |
| `0x21` | 平台 → 终端 | 图片索引矩阵 | `display.image.begin` 成功 |
| `0x22` | 平台 → 终端 | Canvas 索引矩阵 | `display.canvas.open` 成功 |
| `0x31` | 终端 → 平台 | Schema 分片 | `device.schema.begin` 已发送 |

Schema 分片格式由脚本明确为：

```text
[0x31][kind: 0=command, 1=ui][sequence big-endian uint16][JSON chunk]
```

单个完整 Text/Binary WebSocket 消息不超过 9,216 bytes。Indexed surface 支持边长 16/32/64/128，2/4/16 色对应 1/2/4 bpp，索引 payload 最大 8,192 bytes。

因此，平台当前的 8 字节 `0x414E + version + dataType + length` 帧头不是待确认方案，而是与终端样例不兼容的待改造实现。

### 2.3 已确定的消息和能力

| 领域 | 已确定内容 |
| --- | --- |
| Schema | `device.hello`、`device.schema.get`、`device.schema.begin/end`、`device.schemas.ready`、`device.ready` |
| 交互 | `platform.interaction.body.token`；token 对终端不透明 |
| Trigger | PWR/PLUS 的 down、up、short_press、long_press；`platform.trigger.*` |
| Response | `audio.record.start/stop/toggle`、`feedback.rgb.set/off`、`platform.interaction.report` |
| 显示 | `display.section.set`、`display.image.begin/end`、`display.canvas.open/close`，三种主视图互斥 |
| Section | `text/status/metrics/menu/chart/distribution/gauge_section`（UI Schema v2），字段和数量边界已在接入指南给出 |
| 音频 | `pcm_s16le`、22050 Hz、单声道；控制成功后才允许发送 Binary |
| 系统 | `system.volume.set`、`system.brightness.set`、`system.provisioning.start`、`system.reboot` |
| 清理 | `business.reset`：模拟器声明并清规则/录音；LCD085 固件是否声明及 ACK/清理效果存在材料冲突，按 C5 待真机核对；平台仅在运行时 Schema 声明时发送 |

系统音量和亮度为 0–100 整数。菜单会消费 PLUS/PWR 短按，平台不能同时期待相同按键再触发普通业务绑定。

### 2.4 hash 算法

样例脚本的算法已经明确：

```text
UTF-8(JSON，separators=(",", ":")，保留对象插入顺序)
→ SHA-256
→ 小写 hex
```

平台必须按终端实际发送的 Schema 原始规范化规则复现；不得继续使用平台自定义的字段排序或另一套 `CapabilitySchemaV2` 规范化算法。

### 2.5 业务配置：全量场景替换（历史 v2 基线）

**信封**

```jsonc
{ "id": "req-1", "name": "business.scenes.replace", "body": { "scenes": [ /* scene */ ] } }
```

`id` 为 1–63 字节字符串；**信封非法时终端直接丢弃、不返回 result**（平台只能按超时处理，见 §2.1）。

**body**

```jsonc
{ "scenes": [                     // ≤ 8 个
  { "id": "dashboard",            // 1–31 字节，组内唯一
    "bindings": [                 // ≤ 16 条，可为空
      { "trigger": "button.pwr.short_press",   // 1–63 字节，需受支持，组内唯一
        "responses": [            // 1–4 条
          { "name": "audio.record.start" },
          { "name": "platform.interaction.report", "body": { "token": "voice-started" } }
        ] } ] } ] }
```

受支持的 trigger：`button.pwr|plus.{down|up|short_press|long_press}`、`platform.trigger.<token>`。
受支持的 response（未列出即非法）：`audio.record.start|stop|toggle`（无 body）、`feedback.rgb.off`（无 body）、
`feedback.rgb.set`（`r/g/b` 0–255、`brightness` 0–100，全部必填；可选 `mode=solid|blink|breathe|rainbow|chase`，默认 solid）、`platform.interaction.report`（`token` 1–95 字节）。

**语义**

- **全量原子替换**：先解析并校验全部场景，成功后整体换入；失败保留旧配置。
- `{"scenes":[]}` 表示清空规则。替换取消当前激活场景，平台随后通过携带 `scene_id` 的主视图请求重新激活。
- 业务快照、安装关系及顺序均由平台管理，不要求终端支持实例安装、卸载和排序命令。
- **按键释放门**：替换时若某按键正被按住，会被标记"需先释放"，避免旧按压立刻触发新规则。

**错误边界**

| error | 触发条件 |
| --- | --- |
| `not_ready` | 尚未 `device.ready` |
| `resource_limit` | 为新配置分配内存失败 |
| `invalid_config` | **所有**结构 / 上限 / 命名 / 重复 / 参数问题的统一错误码 |
| `busy` | 执行锁或配置锁 100ms 内未取得 |

> ⚠ **`invalid_config` 没有字段级细节**：平台与 AI 只能知道"配置非法"，不知道错在哪。
> **因此平台必须在下发前完成全量本地校验**，终端错误码只作兜底信号、不用于定位；
> "AI 通过结构化错误自愈"也只能建立在平台侧校验之上。若要更好的报错体验，需终端侧补细节。

## 3. 开发前必须裁决的冲突

这里只保留会改变平台核心数据模型或 wire 协议的事项。

| ID | 冲突 | 方案 A | 方案 B | 建议 | 状态 |
| --- | --- | --- | --- | --- | --- |
| C1 | 协议版本 | 接入指南：`lcd085.v1`、单 `capability_hash` | 最新脚本：`lcd085.v2`、command/ui 双 hash | 以最新脚本 `lcd085.v2` 为准，并同步接入指南 | **已裁决：方案 B**（2026-09-21） |
| C2 | Schema 模型 | 接入指南：单个 `device.schema` Event | 最新脚本：command/ui 两份 Schema，经 begin + `0x31` chunks + end | 以脚本的双 Schema 分片流程为准 | **已裁决：方案 B**（2026-09-21） |
| C3 | 业务配置 | 设计/接入指南：`business.update {bindings}` | 最新脚本：`business.scenes.replace {scenes[]}`，显示用 `scene_id` 激活 | 以 scenes 模型为准；它能表达预装多场景和本地切换 | **已裁决：方案 B**（2026-09-21） |
| C4 | 音频异常结束 | 设计稿包含 `audio.abort(reason)` / `buffer_full` | 脚本能力列表和处理逻辑只有 `audio.start/stop` | 明确固件是否实现 abort；若未实现，平台以断流超时收敛 | **已裁决：方案 B（2026-09-21）**：终端**不支持** `audio.abort`；平台移除依赖，异常结束以断流超时（15s）收敛 |
| C5 | 卸载清理能力 | 平台 simulator 的 Command Schema 声明 `business.reset`，handler ACK 并清规则/录音 | LCD085 接入指南记载固件 handler 的清理行为，但也称固件 Command Schema 尚未声明该 request | 不推断固件能力；读取真机本次协商 Schema，只有声明时才测 reset/卸载 | **待 LCD085 真机核对**；未声明时记为固件能力缺失，不能算卸载通过 |

### 3.1 裁决时的代码现状（历史基线，2026-09-21）

> 下表记录 C1–C4 裁决时发现的旧实现差距，不是当前代码状态。当前实现及证据以[交付台账](../../sdui/DELIVERY_CHECKLIST.md) §6 为准。

| ID | 采纳取值 | 依据 | 代码现状（裁决时） |
| --- | --- | --- | --- |
| C1 | `lcd085.v2` + command/ui **双 hash** | 指南 §3.1；脚本 `CAPABILITY_SCHEMA` / `UI_SCHEMA` 两份 hash | 单一 `capability.get`，无双 hash |
| C2 | 双 Schema 分片：`device.schema.get` → `device.schema.begin` + Binary `0x31` 分片 + `device.schema.end` → `device.schemas.ready` → `device.ready` | 指南 §3.1–3.2；脚本分片处理 | 无协商流程，仅 `device.hello` + `capability.get` |
| C3 | `business.scenes.replace{scenes[]}`，scene ≤8 / binding ≤16 / responses 1–4 | 指南 §5.1；脚本 requests 列表 | `business.update{configVersion, triggers[]}` |
| C4 | 不支持；平台以断流超时收敛 | 终端确认（2026-09-21） | 代码已实现 `audio.abort`——**待移除**（含 `V2Names`、`AudioCommandService.abortDownlink`、上行事件注册与测试模拟终端） |

§4 的缺失信息同步收敛：

- **M1**：**已提供**（指南 §6.2 给出 `width/height`、`bits_per_index`、`palette` RGB565、行序与位打包顺序、`max_frame_bytes`）；仅需真机验证颜色与方向。
- **M2**：指南 §5.1 给出 scene/binding/response 数量上限与字段示例；**完整 JSON Schema 与错误边界仍需终端补充**。
- **M3**：仍未提供，生产接入定版前必须补。

仍需关闭的终端信息 / 验收项：

```text
M3: 生产设备认证方式（阻塞生产接入定版）
C5: LCD085 固件 Command Schema 是否声明 business.reset；若声明，确认成功/失败 ACK 与清理效果
```

C1–C3 已按“以 v2 指南与模拟脚本为唯一基线”裁决，平台侧据此进入改造：
文本面改用 `business.scenes.replace`、`display.section.set`、`device.schema.get`/`schemas.ready`；
Binary 面改用单片类型字节；能力 hash 按终端的规范化规则复现。

## 4. 现有材料确实缺失的信息

| ID | 缺失信息 | 为什么需要 | 是否阻塞 |
| --- | --- | --- | --- |
| M1 | `display.image.begin` / `display.canvas.open` 的完整 body 示例：palette 字段名、RGB565 字节序、索引行序和位打包顺序 | 平台必须生成终端可正确显示的像素数据 | **已提供**（指南 §6.2，2026-09-21） |
| M2 | `business.scenes.replace` 的完整 JSON Schema及上限：scene、binding、response 的字段和数量限制 | 当前只能从 Python 解析逻辑反推，缺少正式示例和错误边界 | **已提供**（2026-09-21）：完整结构、上限、语义与错误边界见 §2.5 |
| M3 | 生产设备认证方式：仅 `deviceId`、设备密钥、签名 token 或网关认证 | query 中的 MAC 不能独立证明设备身份 | 不阻塞本地联调，阻塞生产接入定版 |

建议终端侧直接补充两个可执行 JSON/Binary 样例解决 M1/M2，不需要再写长篇设计说明。
（M1、M2 已于 2026-09-21 提供，本行仅作历史说明。）

## 5. 不再列为协议待确认的事项

- Binary 类型和值：脚本已明确。
- 握手承载：query `deviceId` + `device.hello` 已明确。
- 请求、结果、事件判别：脚本和接入指南一致。
- hash 基本算法：脚本已明确；只随 C1/C2 确定最终 Schema 输入。
- Trigger、Response、Section 和系统命令名称：Schema 常量已明确。
- 音频基础格式和方向：接入指南与脚本已明确。
- 真机屏幕颜色、按键、RGB、I2S、扬声器效果：属于验收，不是协议问题。
- 动态工作流节点是否生成临时绑定：属于平台产品和编排设计，不要求终端替平台决策。
- 业务配置 `business.scenes.replace` 的结构、上限、语义与错误边界：终端已提供（§2.5）。
- 音频异常结束：终端**不支持** `audio.abort`，平台按断流超时收敛（C4 已裁决）。

## 6. 正式开发启动条件

1. ~~C1–C3 有结论~~、~~C4~~ **已满足（2026-09-21）**：C1–C3 取方案 B，C4 裁定终端**不支持** `audio.abort`。
2. ~~M2 的完整 Schema 与错误边界~~ **已满足（2026-09-21）**：见 §2.5。
3. ~~M1~~ **已满足**；M3 仍缺，但**只阻塞生产接入**，本地联调与开发不受影响。
4. ~~把最终结论固化到模拟脚本并作为平台契约测试输入~~：已按最终 v2 协议更新模拟终端与平台验收脚本；M0/M2–M10 当前验证证据见[交付台账](../../sdui/DELIVERY_CHECKLIST.md) §6。真实 LCD_085 设备验收仍未完成。

**结论：正式开发启动条件已全部满足**，可以进入平台改造与业务构建实现。
此后不再新增泛化的“待终端确认”项；后续差异按契约缺陷或真机验收问题处理。

## 7. 裁决后的改造目标（历史清单，非当前待办）

> 本表描述 2026-09-21 裁决后尚待实施的目标形态，保留用于追溯；表中“现状”列已经过期。当前实现状态见[交付台账](../../sdui/DELIVERY_CHECKLIST.md) §6，真实设备验收门禁见[平台重构指南](../../sdui/PLATFORM_REFACTOR.md) §5。

| 面 | 现状（代码） | 目标（v2 指南/脚本） |
| --- | --- | --- |
| 能力协商 | `device.hello` + `capability.get`，单 hash | `device.hello`（双 hash）→ `device.schema.get(kind)` → `begin`/`0x31` 分片/`end` → `device.schemas.ready` → `device.ready` |
| 业务配置 | `business.update{configVersion, triggers[]}` | `business.scenes.replace{scenes[]}`（结构与错误边界见 §2.5）；因 `invalid_config` 无字段细节，**校验必须全部在平台侧完成** |
| 主视图 | `display.section` | `display.section.set`（可带 `scene_id`） |
| Binary | 8 字节头（magic `0x414E` + version + dataType + length） | 单首字节类型 + payload |
| 音频 | 已实现 `audio.abort` | **移除对 `audio.abort` 的依赖**（C4：终端不支持）；异常结束以断流超时（15s）收敛 |

改造顺序与门禁见 [交付台账](../../sdui/DELIVERY_CHECKLIST.md)；业务构建侧的模型决策见 [业务构建](BUSINESS_BUILDING.md)。
