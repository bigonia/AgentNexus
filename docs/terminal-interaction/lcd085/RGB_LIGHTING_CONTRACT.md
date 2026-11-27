# RGB 灯光平台接入说明与契约

状态：2026-11-24，工作区源码已实现待合并，尚未构建、刷机或设备/真实平台验收。依据用户确认的协议及“执行代码调整”授权实施。源码位于 `main/main.c` 和 `components/lcd085_business_runtime/`，未提交或合并。所属基线：终端仓库 `BASELINE.md`；公共握手和信封：终端仓库 `contracts/RUNTIME_PROTOCOL.md`。

## 1. 接入范围

LCD_085 配置 8 颗 WS2812，支持逐颗 RGB 颜色、整帧统一刷新及终端自主播放帧序列。编号为驱动顺序 0～7，物理位置需实机核对。AMOLED 当前不支持 RGB。

新增三个命令：

| 命令 | 功能 |
| --- | --- |
| `feedback.rgb.frame.set` | 设置完整一帧并保持 |
| `feedback.rgb.sequence.play` | 提交完整帧序列，由终端自主播放 |
| `feedback.rgb.sequence.stop` | 停止当前序列，保持当前画面或熄灭 |

保留 `feedback.rgb.set` 的整体颜色/预设效果和 `feedback.rgb.off`。新增命令仅支持直接请求，不支持业务 binding。不新增灯光状态查询、执行事件、独立消息类型或通道。

## 2. 初始化与能力读取

协议仍为 `lcd085.v3`，Command Schema 升为 10，UI Schema 保持 4。复用现有初始化流程：

1. 收到 `device.hello`，读取 command/ui 两份 Schema hash。
2. 按 hash 查缓存，未命中时使用 `device.schema.get` 获取对应 Schema，校验原始 UTF-8 字节长度及 SHA-256。
3. 从 Command Schema 的顶层 `rgb` 读取能力，并从 `commands` 确认命令声明。
4. 提交 `device.schemas.ready`，收到 `device.ready` 后才能发灯光命令。每次重连均需完成握手，不能只靠缓存跳过 ready。

LCD_085 当前能力片段如下，不是新增事件：

```json
{
  "rgb": {
    "supported": true,
    "pixel_count": 8,
    "color_format": "rgb888",
    "frame_supported": true,
    "sequence_supported": true,
    "max_frames": 64,
    "min_duration_ms": 20,
    "max_duration_ms": 60000
  }
}
```

平台首先判断 `supported`。AMOLED 上报 `supported:false`、`pixel_count:0`，不能仅根据 frame/sequence 字段或命令声明判断硬件可用。

64 帧、20～60000 ms 是当前实现上报的候选限制，尚未经性能验证；平台必须读取实际声明值，不能写死为所有设备的永久限制。

## 3. 请求、回执与请求 ID

直接通过现有 JSON text 消息通道发送：

```json
{"id":"rgb-001","name":"feedback.rgb.sequence.stop","body":{"end_action":"hold"}}
```

成功回执：

```json
{"id":"rgb-001","ok":true}
```

失败回执：

```json
{"id":"rgb-001","ok":false,"error":"invalid_request"}
```

请求信封字段为 `id`，不是 `request_id`。平台用相同 `id` 关联回执；不同操作使用新 ID。沿用现有请求去重规则，同 ID 重发不能当作重新开始播放的方法。

成功表示参数校验和资源准备成功、命令已经处理，由引擎尽快应用；不保证回执到达时灯珠已经刷新，更不表示序列播放完毕。终端不会发送 `applied/running/completed/stopped/failed` 等灯光执行通知。

## 4. 通用参数规则

| 参数 | 类型与范围 | 默认值 |
| --- | --- | --- |
| `pixels` | 字符串数组，数量恰好等于 `pixel_count` | 必填 |
| 每个像素 | `#RRGGBB`，十六进制大小写均可，`#000000` 熄灭 | 无 |
| `brightness` | 整数 0～100，全局亮度，作用于所有像素 | 100 |
| `duration_ms` | 每帧保持时间，整数，范围按能力声明 | 序列每帧必填 |
| `repeat` | 整数 0～65535，完整序列总播放次数；0 无限循环 | 1 |
| `end_action` | `hold` 或 `off` | `hold` |

可选参数省略时采用默认值，显式 `null` 非法。数值必须为整数，不接受数字字符串或小数值。JSON 数字 `20.0` 与 `20` 具有相同整数值。颜色不接受 `#RGB`、颜色名称、RGBA 或整数。每帧必须提供全部像素，不支持局部 Patch。帧间直接切换，不自动插值；渐变需由平台生成中间帧。

## 5. 整帧设置

```json
{
  "id": "rgb-frame-001",
  "name": "feedback.rgb.frame.set",
  "body": {
    "brightness": 100,
    "pixels": [
      "#FF0000", "#00FF00", "#0000FF", "#FFFFFF",
      "#000000", "#000000", "#000000", "#000000"
    ]
  }
}
```

按索引 0～7 设置颜色，一次统一刷新。成功接受后替换当前预设效果或帧序列，并保持此帧，直到下一条有效灯光命令或重启。

## 6. 自主播放完整序列

```json
{
  "id": "rgb-sequence-001",
  "name": "feedback.rgb.sequence.play",
  "body": {
    "brightness": 80,
    "repeat": 3,
    "end_action": "hold",
    "frames": [
      {
        "duration_ms": 200,
        "pixels": [
          "#FF0000", "#000000", "#000000", "#000000",
          "#000000", "#000000", "#000000", "#000000"
        ]
      },
      {
        "duration_ms": 200,
        "pixels": [
          "#000000", "#FF0000", "#000000", "#000000",
          "#000000", "#000000", "#000000", "#000000"
        ]
      }
    ]
  }
}
```

frames 数量必须为 1～max_frames。以上两帧顺序播放三轮，名义总时长为 `(200+200)×3=1200 ms`，然后保持末帧。repeat=3 是总共三轮，不是首轮外再重复三轮。

首帧尽快显示；每帧保持时间从其刷新后计时。末帧保持时间结束后才进入下一轮，或者执行 end_action。hold 保持末帧；off 熄灭。repeat=0 时持续循环，正常情况下不进入结束动作。

调度和刷新存在耗时，名义时长不是精确完成时间，不承诺硬实时；平台不能按定时器推算结果后宣称已收到完成确认。

## 7. 停止与全部熄灭

停止当前序列并保持当前输出：

```json
{"id":"rgb-stop-001","name":"feedback.rgb.sequence.stop","body":{"end_action":"hold"}}
```

停止当前序列并熄灭：

```json
{"id":"rgb-stop-002","name":"feedback.rgb.sequence.stop","body":{"end_action":"off"}}
```

stop 可省略 body 或使用空对象，此时默认 hold；`body:null` 非法。

如果没有序列正在播放，stop 成功且不影响其他灯效，包括预设效果、单帧，以及已正常结束后保持的末帧。即使 end_action=off，也不将 stop 当作无条件关灯。

要停止所有灯效并熄灭，使用现有命令：

```json
{"id":"rgb-off-001","name":"feedback.rgb.off"}
```

要恢复现有预设效果，使用现有 set，例如：

```json
{"id":"rgb-preset-001","name":"feedback.rgb.set","body":{"r":255,"g":0,"b":0,"brightness":80,"mode":"breathe"}}
```

现有 set 的 r/g/b 和 brightness 必填；mode 默认 solid，可选 solid、blink、breathe、rainbow、chase。

## 8. 原子替换与生命周期

- 新命令完整校验、资源准备成功后才替换旧效果；请求失败保留旧效果。
- 所有设置灯效的命令遵循后接受者替换旧效果；stop 无序列时的无操作规则除外。
- 断线及重新初始化会话不停止已接受的灯效。重连后平台先完成握手，若需改变灯效再发送新命令。
- 灯效不持久化，重启后默认熄灭，不自动恢复序列，不补发播放事件。
- 接受后的运行异常仅由终端本地记录、停止播放并尝试熄灭；不追溯修改成功回执，也不产生新的异步回执。

## 9. 错误与平台处理

| 错误 | 含义与建议 |
| --- | --- |
| `invalid_request` | 参数类型、颜色、像素数、帧数或范围错误；修正后使用新 ID 发送 |
| `rgb_unsupported` | 板型不支持 RGB；隐藏控制入口 |
| `feedback_unavailable` | 灯光引擎或适配回调不可用；检查终端日志 |
| `resource_limit` | 准备序列所需内存不足；旧效果保持，不盲目重试 |
| `feedback_failed` | 沿用现有反馈命令的执行错误；检查终端日志 |

尚未 ready 时沿用公共 not_ready 等错误规则。新增自定义命令的驱动故障发生在接受之后时，只记本地日志，不会补发 feedback_failed 回执。

如果回执超时，平台不能断言命令未执行。按现有同 ID 重试/去重约定处理；不要持续用新 ID 重发 play，否则会反复替换、从首帧开始播放。不存在灯光状态查询用于事后确认。

## 10. 消息大小与平台实现建议

WebSocket 沿用现有 9216 字节接收消息上限，帧数符合限制不代表消息大小必然符合限制。一个含 64 帧、每帧 8 个颜色的紧凑请求示例约 7356 字节；实际以完整 UTF-8 请求字节数计算。发送时压缩 JSON 空白，不把本文排版后的长序列原样发送。BLE 继续遵循已有中继通道自身限制，不据 WebSocket 上限推断 BLE 保证。

平台可将 8 颗灯展示为 8 个像素，编辑后提交完整帧。动画在平台生成完整帧序列，一次下发给终端，不依赖网络逐帧定时。先根据 supported 和 pixel_count 启用编辑器，再按设备声明校验帧数与时长。UI 只显示命令处理成功，不显示未经确认的“播放完成”。

## 11. 验证范围与待联调

已完成源码审查、两板型 Schema JSON 离线解析、新命令仅 request 声明检查、64 帧紧凑请求大小计算、文档链接及差异格式检查。未构建、未刷机、未设备或真实平台测试。

设备联调需确认：灯珠编号及颜色、单帧保持、有限/无限循环、首末帧时序、hold/off、无序列 stop 不影响预设效果、非法输入不替换旧效果、断线续播、重启熄灭及驱动异常处理。候选容量和时长限制经性能验证后再确定最终可保证值。

> 本文来自终端提供的 2026-11-24 接入契约；所述源码路径及构建状态属于终端仓库。平台接入已按本文实现，真实设备联调仍待执行。
