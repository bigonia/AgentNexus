# 能力包装与调试通道（讨论稿）

> 建档：2026-09-30。**本文是讨论稿，不是结论**；定下来之前不写进活跃文档。
> 相关已定：业务模型 §5.1（内建出口不是契约）、§16.2.1（能力清单）、R2（终端 Schema 是唯一事实）、R3（来源不进配置）。
> 讨论来源：2026-09-30 关于"调试页要能验全部命令"与"平台应该做能力包装"的两点。

## 1. 为什么要有"包装"这一层

三件事指向同一个东西：

1. **调试要能验能力**——设备声明的命令里，有的要一串时序（`audio.start` → 二进制帧 → `audio.stop`）、有的要特殊参数（调色板索引帧）、有的平台根本发不出去（`binding`）。调试页不该让使用者去手工拼这些；
2. **业务要能配步骤**——业务作者看到的应该是"显示界面 / 播放音频 / 录音"，不是 wire 命令；
3. **换终端类型不想改调用方**——调用方只认"能力名 + 参数"，变化的应该是"这个能力在这台设备上怎么拼"。

**现状不是零**：下行播放已经是一个包装体（`AudioCommandService` 一条调用包掉 `audio.start` + 帧 + `audio.stop`，调试页的预设提示音/文本合成就是它的壳）；上行的**料也齐了**（`UplinkAudioCapture` 把一次录音归档成 artifact，`/devices/{id}/artifacts/latest?type=audio_recording` + `/artifacts/{id}/blob` 能取），**缺的只是壳**。

## 2. 三层结构

```
原子层   设备声明的命令（command schema：requests + responses）—— 唯一事实（R2）
   │
包装层   平台实现的"能力"：语义名 + 需要的原子能力 + 时序 + 参数翻译 + 产出
   │     可用性一律由原子层的 schema 判定（不猜能力）
   │
出口层   ① 调试页（直接执行，验能力）
         ② 业务编辑面（作为一个步骤，配业务）—— 同一个包装，两个出口
```

## 3. 能力清单（包装体）

三档：**A 时序型**（真包装）、**B 薄包装**（一对一，平台只做校验与调用）、**C 平台机制**（业务运行时内部用，不进业务清单）。

| # | 包装体（语义名） | 档 | 需要的原子能力 | 对外参数 | 产出 | 可用性判据 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | `ui.show` 显示界面 | A | request: `display.section.set`（可带 `scene_id`） | 界面资源 + 字段值 | 无 | 声明 `display.section.set`，且 Section 类型在该设备 `surface.ui.sectionTypes` 内 |
| 2 | `image.show` 显示一帧图像 | A | request: `display.image.begin` → Binary `0x21` → `display.image.end` | `width/height`（16/32/64/128，须相等）、`bits_per_index`（1/2/4）、`palette`（RGB565，2/4/16 个）、像素索引 | 无 | 声明 `display.image.begin` / `display.image.end` |
| 3 | `canvas.show` 打开画布推多帧 | A | request: `display.canvas.open` → 多个 Binary `0x22` → `display.canvas.close` | 同 2 | 无 | 声明 `display.canvas.open` / `display.canvas.close` |
| 4 | `audio.play` 播放音频 | A | request: `audio.start`（`download` / `pcm_s16le` / 22050 / 1）→ Binary `0x12` → `audio.stop` | PCM，或文本（平台有 TTS 时） | 无 | 声明 `audio.start` / `audio.stop` |
| 5 | `audio.record` 录音 | A | **binding**: `audio.record.start` / `audio.record.stop`（或 `toggle`） | 最长时长（平台侧截断） | **音频产物**（artifact，可下载/回放） | 声明 `audio.record.*`，且 `usableIn` **含 binding** |
| 6 | `feedback.rgb` 灯效 | A | `feedback.rgb.set` / `feedback.rgb.off` | `r/g/b`（0～255）、`brightness`（0～100） | 无 | 声明 `feedback.rgb.*` |
| 7 | `system.volume` 音量 | B | request: `system.volume.set` | `value`（0～100） | 无 | 声明 `system.volume.set` |
| 8 | `system.brightness` 亮度 | B | request: `system.brightness.set` | `value`（0～100） | 无 | 声明 `system.brightness.set` |
| 9 | `system.reboot` 重启 | B | request: `system.reboot` | 无 | 无 | 声明 `system.reboot` |
| 10 | `system.provisioning` 启动配网 | B | request: `system.provisioning.start` | 无 | 无 | 声明 `system.provisioning.start` |
| 11 | `business.reset` 清理业务配置 | B | request: `business.reset` | 无 | 无 | 声明 `business.reset`（C5：真机是否声明待核） |
| 12 | `scenes.replace` 下发规则表 | C | request: `business.scenes.replace` | 完整场景列表 | 无 | 声明 `business.scenes.replace` |
| 13 | `scene.enter` 进入规则入口 | C | request: `business.trigger` | `token` | 无 | 当前激活规则组里有该 `platform.trigger.<token>` |
| 14 | `view.republish` 重推当前视图 | C | 用留存的主视图快照重发 `display.section.set` | 无 | 无 | 有主视图快照（已有实现） |
| 15 | `capability.sync` 重新协商能力 | C | request: `device.schema.get`（command/ui）+ 分片流校验 | 无 | 新的能力快照 | 声明 `device.schema.get`（已有实现） |
| 16 | `interaction.report` 续接上报 | C | **binding**: `platform.interaction.report` | `token`（平台生成） | 无 | 声明该动作（平台机制，**不给用户配**） |

**出口分配（讨论点）**

| 档 | 调试页 | 业务编辑面 |
| --- | --- | --- |
| A（1–6） | ✅（1/4/14 已有壳，2/3 有画布页，5 缺壳） | ✅ 作为步骤（4 已有；1 已有；5 待补产出契约；2/3 待定要不要开放） |
| B（7–11） | ✅ 试发/运维 | ❌ 建议不进（按 2026-09-30 讨论：`request` 类 wire 命令不给业务作者；要开放就走 A 档登记） |
| C（12–15） | ✅（12/13 现在被前端隐藏；14/15 已有页面） | ❌ 平台机制 |
| 16 | ❌（属性上是平台机制） | ❌ |

## 4. 包装实现说明（一个包装体要写清什么）

八件事，缺一件这个包装就不算定义完整：

| 字段 | 说明 | 例（`audio.record`） |
| --- | --- | --- |
| `name` | 语义名，稳定、与设备无关 | `audio.record` |
| `kind` | `timed`（时序型）/ `thin`（薄型）/ `platform`（平台机制） | `timed` |
| `requires` | 需要的原子能力，按用途分组（request / binding / binary） | `binding: [audio.record.start, audio.record.stop]` |
| `entry` | **怎么进入**；binding 类必须写清入口（本地规则 / `platform.trigger.<token>`） | 本地规则，平台以 `platform.trigger` 触发 |
| `steps` | 时序与失败收尾 | 开始 → 上行 PCM → 结束；任一步失败即收尾（不重启流） |
| `params` | 对外参数 → 每步 `body` 的翻译 | 最长时长 → 平台侧截断（2 MiB / 47.5s） |
| `produces` | 产出（值类型 + 归档方式） | `audio`（artifact） |
| `availability` | 可用性判据 + **不可用时的原因** | 未声明 `audio.record.*` 或 `usableIn` 不含 binding |

三条硬规则：

1. **包装体自己不猜能力**：可用性一律由原子层 schema 判；缺项就"不可用 + 原因"，不降级、不兜底；
2. **来源不进配置**（R3）：同一个包装体不管背后是终端命令还是平台实现，对外只有一个名字；
3. **一个包装、两个出口**：调试页直接执行，业务编辑面作为一个步骤——同一份声明，不写两套。

## 5. 调试通道：binding 动作怎么验（2026-09-30 讨论）

**问题**：调试页要能验全部命令，但 `binding` 动作平台**发不出去**（`PlatformRequestDispatcher` 下发前查 `usableIn=request`，没有就直接 `unsupported`）。所以不能靠"把 binding 列进请求列表"。

**两个方案**：

| 方案 | 内容 | 评估 |
| --- | --- | --- |
| (a) 改终端逻辑，让 binding 也能被请求 | 改生产语义：录音不再与规则组同生命周期 | **不推荐**。会出现"规则已替换、录音还在跑"的孤儿状态；而且这是把调试便利写进生产协议 |
| (b) 终端提供一种**临时规则**通道：平台下发一份临时规则，单独验证该能力 | 生产语义不动，只在调试期加一条侧路 | **推荐**（需求方 2026-09-30 倾向此方案） |

**(b) 要终端先回答的 5 个问题**（都是协议事实，平台不能替它定）：

| # | 问题 | 为什么必须先定 |
| --- | --- | --- |
| W1 | 临时规则的**生命周期**：多久失效？断开即失效？显式清除？下次视图下发即失效？ | 决定平台要不要做超时清理与恢复 |
| W2 | 与正式规则组的**关系**：同一张表的附加项，还是独立槽位？同一 trigger 同时出现在两边怎么办？ | 决定会不会打断正在跑的业务 |
| W3 | **激活方式**：仍要求随视图下发带 `scene_id`，还是下发即生效？ | 若"下发即生效"，这是新的终端行为，要写进端云契约 |
| W4 | 占不占**规则额度**（§15.7：整机上限 8 个 scene）？ | 决定调试会不会挤掉业务额度 |
| W5 | **准入**：怎么保证只有调试面能下发临时规则，生产业务配置走不了这条路？ | 否则它会变成"绕过规则模型"的后门 |

**不改终端也能做的退路（记为 (b')）**：调试页下发一份**正式**的临时场景（走 `business.scenes.replace`）并推视图激活，用完清掉。代价明确：**占用激活规则组、会打断在跑的业务**，所以只适合"设备当前没有生效业务"时用。

## 6. 待确认（编号）

> 编号已统一到 [OPEN_QUESTIONS.md](OPEN_QUESTIONS.md)：方案 (b) 的四个终端交互问题 → **B1**，
> 包装体声明放哪 → A2/A3 之后，分档与出口分配 → **A1**。下表保留原始记录，供追溯用。

| # | 待确认 | 卡住什么 |
| --- | --- | --- |
| W1–W5 | 见 §5 | 调试通道形态（方案 b 的可行性） |
| W6 | 包装体声明**放在哪**：成为动作目录的一部分，还是独立一份注册表？ | 调试页与业务编辑面怎么读同一份 |
| W7 | 能力清单（§3）的**分档与出口分配**认不认？特别是 B 档"不进业务编辑面" | "清单装什么"的边界 |
| W8 | `image.show` / `canvas.show` 要不要开放给业务编辑面（现在只有调试的画布页） | 业务可配动作范围 |
| W9 | 包装体的"不可用原因"要不要进业务编辑面的校验提示（例如"这台设备没有录音能力"） | 校验信息形态 |
