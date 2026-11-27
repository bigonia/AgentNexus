# 渐进发现、作品复用与灯光控制

## 当前平台实现

MCP 仍使用 `nexus_guide/nexus_discover/nexus_read/nexus_execute` 四个固定入口，不新增终端交互通道。

`nexus_discover` 增加 `level`：

| level | 内容 |
| --- | --- |
| `use`（默认） | 直接展示、通知、预设灯光等简单操作 |
| `reuse` | 已有作品、图片音频素材、Lua 模块的读取和复用 |
| `custom` | Canvas／灯效创作、Lua 开发部署、自动化开发等高级能力 |
| `all` | 当前权限下所有操作 |

分组或关键词搜索仍每页最多 8 项摘要。`name` 独立查询单个完整契约，不受层级筛选影响；层级不改变授权，发现与执行均重新检查权限。普通文字无需读取自定义契约。`show_content` 不再展开全部 Canvas 参数，创作时才读取 `get_display_options(format=canvas)` 或 `get_creation_contract(kind=canvas)`。

## 平台作品库

`list_creations(kind,page)` 每页返回 8 项摘要；`get_creation(creationId)` 读取指定作品完整内容。首版类型为 `canvas` 和 `light_sequence`。

1. `get_creation_contract(kind)` 按需取得一种内容契约。
2. Canvas 可先 `preview_canvas`；已有作品可 `preview_creation`，预览不操作设备。
3. `save_creation(requestId,title,kind,content,derivedFrom?)` 完整校验后保存，单件最多 256 KiB。
4. `use_creation(requestId,creationId,deviceId?)` 使用固定版本，按现有异步操作机制返回结果，用 `get_operation` 查询平台操作记录。

每个 `creationId` 都是不可变版本，SHA-256 包含作品类型及按键排序的 JSON 内容。修改时另存，可通过 `derivedFrom` 保留来源；旧 ID 的内容不变。保存请求按用户与 requestId 唯一，同一标识不能用于不同内容或标题。所有作品读写和派生校验均限定当前用户。

保存验证内容格式，不代表任意设备可执行；使用时仍检查目标能力。Canvas 的创建、预览与使用复用同一渲染器。灯效预览提供原始帧颜色时间线数据，不代表实物亮度、位置或调度精度。临时操作仍可直接发送，无需先保存。

`use_creation` 可覆盖灯效 `repeat/brightness`，不修改保存内容；Canvas 可指定 `durationSeconds`。不同类型的播放参数不能混用。

已有图片音频继续使用素材库及自动同步、清单核对；Lua 继续使用模块库和独立部署、重启、验证流程。作品库不把这些内容重新包装为一种终端文件格式，也未增加统一时间轴或终端本地 binding；平台工作流复用见[工作流作品引用](WORKFLOW_CREATION_REUSE.md)。

Flyway `V45__immutable_creations.sql` 创建 `sdui_creation`。作品持久化；现有平台操作记录仍仅在当前进程保留 24 小时。服务重启或记录过期后，不能推断设备未执行，也不能盲目重发灯光播放请求。

## 灯光操作

| 平台操作 | 终端请求 |
| --- | --- |
| `set_light` | `feedback.rgb.set`，简单颜色和预设效果 |
| `light_off` | `feedback.rgb.off`，停止所有灯效并熄灭 |
| `set_light_frame` | `feedback.rgb.frame.set`，逐灯整帧设置 |
| `play_light_sequence` | `feedback.rgb.sequence.play`，设备自主播放完整序列 |
| `stop_light_sequence` | `feedback.rgb.sequence.stop`，`end_action=hold/off`，默认 hold |

沿用现有请求信封与回执，顶层请求标识为 `id`。不增加 `feedback.rgb.state`、状态查询或播放结束通知。成功只表示现有终端回执确认，不代表整个序列播放结束。平台的 `get_operation` 是操作记录查询，不是灯光状态查询。

序列 `repeat` 默认 1；`3` 表示完整播放三次；`0` 无限循环；负数非法；有限次数上限 65535。`brightness` 默认 100，`end_action` 默认 hold。每帧灯珠数必须一致并等于设备的 pixel_count，颜色为大小写均可的 `#RRGGBB`；不自动插值。

帧数、灯珠数和时长在执行时按设备的实际能力声明校验，不把候选的64帧和20～60000ms写成平台永久限制。发送前检查完整请求字节数，预留 63 字节请求 ID，超过平台配置与终端9216字节上限中的较小值时直接拒绝。

### 终端提供的能力契约

终端提供了源码已实现、尚未构建刷机或真机验证的接入契约，平台据此接入。协议lcd085.v3，Command Schema 10，UI Schema 4。平台仅在终端 command schema 明确声明对应命令可从 request 调用，且根节点包含以下 `rgb` 限制时允许自定义帧或序列下发。完整契约见[终端灯光说明](../../../terminal-interaction/lcd085/RGB_LIGHTING_CONTRACT.md)，尚未经过真实设备验收；不通过额外查询获取，也不将显示类型当作是否有灯的依据。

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

`get_notification_options` 返回简单灯光能力及自定义序列能力／限制。不支持或缺少声明时明确拒绝，不猜测默认 8 灯，不回退到其他灯效。

终端仍需保证：全部校验和资源准备成功后才替换旧效果；拒绝保留原效果；首帧尽快显示；末帧完整保持后才重复或结束；重启默认熄灭。断线继续执行与接受后故障处理仍须由固件落实。

## 灯光清理归属

所有经 `PlatformRequestService` 发送的 RGB 命令在平台更新一次性归属标识，通知结束或音频结束时，只能清理自身仍持有的灯光命令。新命令已发送但结果未知时，也保守跳过旧清理，防止覆盖新操作。断线或连接替换使旧清理资格失效。

该标识不表示终端当前状态，不持久化，不要求终端回传。音频跟随灯若关联播放已经结束，直接跳过，不能以迟到的关灯命令覆盖其他灯效。设备本地绑定触发的灯光没有平台命令归属通知，本机制不声称能够识别该类本地覆盖。

## 验证范围

编译及针对发现分层、版本不可变与用户隔离、灯效预检、灯光清理归属的单元验证。未运行数据库迁移集成验证，未部署，未进行终端性能和实物效果验收。前端类型检查和构建已通过，尚未进行真实前后端或设备验收。

## 调试界面

现有请求目录额外返回顶层rgb能力对象；supported=false时隐藏所有灯光操作。调试台支持预设、逐灯整帧、序列帧编辑、0无限循环、停止并保持、停止序列并熄灭及全部关灯。后三者严格区分：没有正在运行的序列时，两种sequence.stop均为无操作，只有off无条件熄灭。成功只展示命令已处理，不推断刷新或播放完成。所有入口共享下发前校验；握手未ready时不发送。


## 工作流复用

Agent、工作流V2、Studio和临时互动可通过固定creationId共享灯光／Canvas作品；调用方不再复制帧数据。入口、版本及执行边界见[工作流复用灯光与Canvas作品](WORKFLOW_CREATION_REUSE.md)。
