# LCD_085 v3 命令模型与平台协议

本文供平台业务开发与协议联调使用，对应终端协议 `lcd085.v3`。终端每次连接实际支持的字段和能力，以运行时返回并经 SHA-256 校验的 Command Schema、UI Schema 为准；本文说明两份 Schema 的关系及当前固件实现。

## 1. 核心模型

v3 不再把“请求命令”和“Binding Response”维护为两张含义交叉的清单，而是分为四类：

| 模型 | 含义 | 方向 |
|---|---|---|
| `commands` | 终端能执行的命令；`invocable_from` 指明入口 | 平台 Request 或本地 Binding |
| `triggers` | 触发当前规则组的本地按键或平台触发器 | 终端内部 |
| `binding` | Trigger 命中后顺序执行的 Step | 终端内部 |
| `events` | 终端主动上报的事实或业务意图 | 终端 → 平台 |

`invocable_from:["request"]` 只允许平台发 Request；`["request","binding"]` 同时允许平台直接调用和规则本地执行。当前没有仅限 Binding 的 Command。Binding 的 `do:emit` 是上报 Event，不是执行远程命令。Request 的 `{id,ok,error?}` 是同步协议结果，也不是 Binding Response。平台收到 `business.interaction` 后自行决定业务动作，必要时再发新的 Request。

## 2. 文本消息封装

WebSocket 文本帧为 UTF-8 JSON。平台请求与终端结果通过 `id` 关联；终端主动事件只有 `name`，没有 `id`。

```json
{"id":"volume-1","name":"system.volume.set","body":{"value":60}}
```

```json
{"id":"volume-1","ok":true}
```

```json
{"id":"volume-1","ok":false,"error":"invalid_request"}
```

```json
{"name":"business.interaction","body":{"token":"dashboard-refresh"}}
```

请求 `id` 为 1～63 UTF-8 bytes 的字符串。同一连接最近 8 个结果会按 `id` 缓存；重发相同 `id` 返回缓存结果，不重新执行。不同操作不得复用 `id`。`ok:true` 表示请求在同步处理边界被接受/执行，不等于音频已经播完、录音已经结束或每个 Binary 帧都被消费。

## 3. Command 清单与调用来源

| Command | 调用来源 | 关键参数 / 作用 |
|---|---|---|
| `business.reset` | Request | 清除业务规则和表面，停止音频、RGB，返回等待页 |
| `business.scenes.replace` | Request | `scenes` 全量替换；成功后取消当前激活组 |
| `business.trigger` | Request | `token` 1～63 bytes；触发当前组的 `platform.trigger.<token>` |
| `display.section.set` | Request | `type` 为 UI 模板类型；可选 `scene_id` |
| `display.image.begin` / `display.image.end` | Request | 建立/结束单帧 Image；begin 可选 `scene_id` |
| `display.canvas.open` / `display.canvas.close` | Request | 建立/结束多帧 Canvas；open 可选 `scene_id` |
| `system.volume.set` / `system.brightness.set` | Request | `value` 整数 0～100 |
| `system.provisioning.start` / `system.reboot` | Request | 配网/重启 |
| `feedback.rgb.set` / `feedback.rgb.off` | Request、Binding | set：`r/g/b` 整数 0～255，`brightness` 整数 0～100 |
| `audio.capture.start` / `audio.capture.stop` / `audio.capture.toggle` | Request、Binding | start/toggle 可选 `context`，1～63 UTF-8 bytes；录音流上行 |
| `audio.playback.start` / `audio.playback.stop` | Request | 下行 PCM 播放会话；start 要求 `pcm_s16le`、22050 Hz、单声道 |
| `device.schema.get` / `device.schemas.ready` | Request | 握手阶段获取 Schema / 确认双方 hash |

所以当前可本地执行的 Command 恰好是 `feedback.rgb.set/off` 和 `audio.capture.start/stop/toggle`，它们都是完整 Command 集的子集。重置、音量、播放、UI、规则配置等不进入 Binding。平台触发器也不是“远程命令”特例：`business.trigger` 是 Request，`platform.trigger.<token>` 是 Trigger，命中后仍执行普通 Binding Step。

## 4. 规则配置、执行与激活

规则只能通过 `business.scenes.replace` **全量替换**；不支持读取、patch、单组删除或独立激活。最多 8 个 scene，每个最多 16 个 binding，每个 binding 有 1～4 个 step。`scene.id` 为 1～31 bytes，组内 trigger 不能重复。清空使用 `{"scenes":[]}`。Step 顺序执行，遇错即停，先前效果不回滚。

支持 `button.pwr.{down,up,short_press,long_press}`、`button.plus.{down,up,short_press,long_press}` 和 `platform.trigger.<token>`。Step 只有两种：`do:command` 调用 `invocable_from` 含 `binding` 的 Command，或 `do:emit` 上报 `business.interaction`（`token` 1～95 bytes）。

```json
{
  "id":"rules-1",
  "name":"business.scenes.replace",
  "body":{"scenes":[
    {"id":"dashboard","bindings":[
      {"trigger":"button.plus.short_press","steps":[
        {"do":"command","name":"feedback.rgb.set","body":{"r":0,"g":96,"b":255,"brightness":35}},
        {"do":"emit","name":"business.interaction","body":{"token":"dashboard-refresh"}}
      ]},
      {"trigger":"platform.trigger.hint","steps":[
        {"do":"command","name":"feedback.rgb.off"}
      ]}
    ]}
  ]}
}
```

规则写入成功只表示配置已保存，**尚未激活**。随后平台发送新的业务主视图，并在 `display.section.set`、`display.image.begin` 或 `display.canvas.open` 的 body 中带 `scene_id`；视图建立成功时规则组同步切换。不带 `scene_id` 则新视图生效，但无激活规则组。

```json
{"id":"view-1","name":"display.section.set","body":{"type":"text_section","title":"仪表盘","text":"已就绪","scene_id":"dashboard"}}
```

```json
{"id":"hint-1","name":"business.trigger","body":{"token":"hint"}}
```

第二个请求会匹配 `platform.trigger.hint`。若 `scene_id` 不存在，返回 `scene_not_found`，原视图和原激活组保持不变。按键优先级为系统保留操作 > UI 原生交互 > Scene 规则。`menu_section` 原生占用 `button.plus.short_press` 和 `button.pwr.short_press`；若同一 scene 绑定这两个 Trigger，主视图请求返回 `ui_rule_conflict`，原状态不变。

## 5. UI Schema 与主视图

UI Schema 独立于 Command Schema，描述 `display.section.set` 的模板字段，以及 Image/Canvas 的像素参数。终端只有一个 128×128 业务主视图，新视图替换旧视图。模板类型为 `text_section`、`status_section`、`metrics_section`、`chart_section`、`menu_section`。菜单确认选项时，终端上报 `business.interaction`，其 `token` 为菜单项配置的 token。

Image 和 Canvas 使用完整的 indexed surface：宽高相同且为 16/32/64/128，`bits_per_index` 为 1/2/4，RGB565 `palette` 项数相应为 2/4/16；索引高位优先，最大帧负载 8192 bytes。Image 是 begin → 一帧 `0x21` → end；Canvas 是 open → 多帧 `0x22` → close。均须等待 begin/open 的成功结果后再发 Binary。UI Schema 的当前 `ui_schema_version` 为 1；不能仅凭版本号推断字段未变，仍须校验其 hash。

## 6. 连接握手与 Schema 获取

每次新建或重连都重新执行：终端 `device.hello` → 平台按 hash 查缓存，缺失时分别获取 Command/UI Schema → 平台 `device.schemas.ready` → 终端 `device.ready`。平台仅在收到 `device.ready` 后下发业务；此前普通业务 Request 返回 `not_ready`。

```json
{"name":"device.hello","body":{"protocol_version":"lcd085.v3","command_schema_hash":"<SHA-256>","ui_schema_hash":"<SHA-256>"}}
```

```json
{"id":"schema-1","name":"device.schema.get","body":{"kind":"command"}}
```

终端以 `device.schema.begin`（`kind/hash/length/chunks`）开始，随后发送 `chunks` 个 `0x31` Binary 帧，以 `device.schema.end`（`kind/hash`）结束。`device.schema.get` 的 Result 不承载 Schema 内容。每个分片：`[0x31][kind: 0=command, 1=ui][seq: uint16 大端][最多 768 bytes 原始 UTF-8 JSON]`，序号从 0 连续递增。平台必须核对 kind、分片数、总长度、SHA-256 和 JSON 解析结果，失败内容不得缓存或确认 ready。两份 Schema 可各自按 `kind + hash` 缓存；命中时仍须对缓存原始字节重新验 hash。

```json
{"id":"ready-1","name":"device.schemas.ready","body":{"command_hash":"<command SHA-256>","ui_hash":"<ui SHA-256>"}}
```

```json
{"name":"device.ready","body":{"protocol_version":"lcd085.v3"}}
```

Ready 后平台先恢复完整 `business.scenes.replace`，再恢复携带 `scene_id` 的当前业务主视图。连接断开时取消该连接的 pending 请求和流；音频、Image、Canvas 不能跨连接续传。终端可能保留旧规则，但平台不能依赖它，必须重新投影期望配置。

## 7. 音频、Binary 与主动事件

| Binary 首字节 | 方向 | 内容 / 前置条件 |
|---|---|---|
| `0x11` | 终端 → 平台 | 录音 PCM；采集开始后 |
| `0x12` | 平台 → 终端 | 播放 PCM；`audio.playback.start` 成功后 |
| `0x21` | 平台 → 终端 | Image 完整索引帧；begin 成功后 |
| `0x22` | 平台 → 终端 | Canvas 完整索引帧；open 成功后 |
| `0x31` | 终端 → 平台 | Command/UI Schema 分片 |

音频均为单声道 `pcm_s16le`、22050 Hz。平台播放流程：`audio.playback.start` → 等待 Result 成功 → 多帧 `[0x12][PCM]` → `audio.playback.stop`；stop 是结束发送的标记，已入队数据可继续播放。start 的成功 Result 不保证扬声器已经出声，协议没有逐帧播放 ACK。采集由 Request 或 Binding 调用 `audio.capture.start/stop/toggle`；终端通过 `audio.capture.started`、`audio.capture.stopped` 事件标记会话，中间发送 `[0x11][PCM]`。录音与播放互斥。

Command Schema 中的主动事件包括 `device.hello`、`device.schema.begin/end`、`device.ready`、`business.interaction`、`audio.capture.started/stopped`。事件不需要平台 Result。`business.interaction` 表示终端交互意图，**不**表示终端已经完成平台业务。平台应以 token 路由业务，再决定是否下发新的 Command、规则或 UI。

## 8. 与旧协议的迁移边界

| 旧模型 | v3 |
|---|---|
| Request 命令表 + Binding `responses` 表 | 统一 `commands` + `invocable_from`；Binding 使用 `steps` |
| Binding 中的 `platform.interaction.report` | `{"do":"emit","name":"business.interaction","body":{"token":"..."}}` |
| 上行 `platform.interaction` | 上行 `business.interaction` |
| `audio.record.start/stop/toggle` | `audio.capture.start/stop/toggle` |
| 下行 `audio.start/stop` | `audio.playback.start/stop` |
| 上行 `audio.start/stop` | `audio.capture.started/stopped` |

v3 不兼容旧 `binding.responses`、`audio.record.*` 和旧握手字段；不要做静默降级。平台应按连接的 `protocol_version` 与两份 Schema hash 选择实现，并由运行时 Schema 决定可用能力。
