# Agent 接入第一阶段实施记录

日期：2026-10-10

依据：[AGENT_ACCESS_DESIGN.md](AGENT_ACCESS_DESIGN.md)（第一阶段：原子能力）。本文记录已落地的接口形态、
实施期决策与端到端验证证据。设计文档 §6 列出的"凭据签发"未做（开发期沿用平台既有身份机制），
其余待补细节按下文定案。

## 1. 已落地范围

| 工作项 | 内容 | 状态 |
| --- | --- | --- |
| G1 | 设备发现 + 能力档案（profileId 内容 hash 去重），离线可读 | 已完成 |
| G2 | 七类原子操作（speak / tone / play_audio / light / light_off / show_page / show_image / play_canvas），一次提交、简单成功/失败响应 | 已完成 |
| G3 | 简单审计日志（sdui_agent_access_log，V14 迁移）+ 查询接口 | 已完成 |
| G4 | MCP 入口（/api/v1/sdui/mcp/agent，与 HTTP 共用执行逻辑） | 已完成 |

代码位置：执行逻辑集中在 `sdui/agent/`（AgentProfileService / AgentDeviceService /
AgentOperationService / AgentAccessLogEntity）；HTTP 面 `sdui/controller/AgentAccessController`；
MCP 面 `sdui/controller/AgentMcpController`；迁移 `V14__agent_access_log.sql`。

## 2. 接口形态（定案，取代设计文档中的"示意结构"）

### 接入导出页面

前端 SDUI 菜单新增 **Agent 接入**（`/sdui/agent-access`），个人中心原 Token 导出入口改为跳转此页。
填写调用方可访问的服务根地址后，可下载 `agentnexus-access.zip`，包含：

- `mcp.json`：原子能力 MCP 地址及 Bearer 请求头。
- `http.json`：HTTP API 根地址、请求头、账号、凭据有效期和设备发现地址。
- `README.md`：设备发现、能力查询、原子操作和真机测试说明。

页面也支持直接复制 MCP 配置，预览中隐藏实际凭据。当前仍复用登录 JWT，没有新增独立凭据签发；
凭据过期后需重新登录并导出。开发环境应填写后端地址，或确认前端代理地址可被调用方访问。
本次导出用于第一阶段原子能力，与部署详情中的业务触发器凭据导出分开。

### 2.1 发现与契约

- `GET /api/v1/sdui/agent/devices` → `{devices: [{id, name, online, profileId, summary}]}`
- `GET /api/v1/sdui/agent/devices/{deviceId}/profile` → 能力档案详单
- `GET /api/v1/sdui/agent/profiles/{profileId}` → 同上，按内容标识反查（当前账号内任一可见设备命中即可）
- `GET /api/v1/sdui/agent/access-log?limit=N` → 当前账号最近调用日志

档案 = `{profileId, protocolVersion, schemaVersion, operations[], surface{screen, ui, image, canvas, audio}}`。
`profileId = "cap_" + SHA-256(键排序 JSON(档案内容))[:24]`；在线态、设备名不参与计算；
档案从 `knownSchemaOf`（协商态优先、回落留存快照）构建，**设备离线仍可读**。

### 2.2 操作（POST /api/v1/sdui/agent/devices/{deviceId}/...）

| 路径 | 提交形态 | 终端确认点 |
| --- | --- | --- |
| `/speak` | JSON `{text≤500}` | audio.playback.stop 被确认 |
| `/tone` | JSON `{tone: short\|double\|low}` | 同上 |
| `/audio` | multipart `file`（WAV 或常见格式，ffmpeg 转 22050/mono/s16，PCM≤2MiB） | 同上 |
| `/light` | JSON `{r,g,b:0..255, brightness:0..100}`（设备声明了约束按声明的） | feedback.rgb.set 被确认 |
| `/light/off` | 空 | feedback.rgb.off 被确认 |
| `/page` | JSON `{sectionType, fields, sceneId?}` | display.section.set 被确认 |
| `/image` | multipart `file`（PNG/JPEG≤2MiB → 128×128 4bpp 索引帧） | display.image.end 被确认 |
| `/canvas` | multipart `files[]`（1..120 张，按上传顺序）+ `fps`（1..30，默认 10） | display.canvas.close 被确认 |

成功响应均只表示"本次请求可取得的终端响应确认"（档案每项操作的 `confirmation` 字段逐条写明），
音频类成功不表示扬声器播放结束。页面/图片/Canvas 成功后清除业务屏幕归属（与调试台一致）。

### 2.3 错误与状态码（§6 待补细节之定案）

外部调用方按 HTTP 状态码重试告警（同 ExternalTriggerController 的取舍），不包 ApiResponse：

- 200 成功；404 `device_not_found`；409 `device_offline` / `audio_busy`；
- 400 `invalid_value` / `unsupported` / `capability_not_synced` / `tts_unavailable` / `audio_decode_failed`；
- 504 `timeout`；500 `internal_error`。body 恒为 `{ok, operation, deviceId, error?, reason?, detail?}`。

### 2.4 MCP（/api/v1/sdui/mcp/agent）

Streamable HTTP 无状态，协议帧与 BusinessMcpController 同款。工具：
list_devices、get_profile、speak、play_tone、play_audio、set_light、light_off、show_page、
show_image、play_canvas。文件类输入以 base64 承载（§3.4 保持一次操作语义）。
工具结果带 `structuredContent`，失败 `isError=true`。

## 3. 实施期决策

1. **执行逻辑零新造**：音频三类复用调试台统一音频下行（DebugOperations：在线检查/能力门禁/
   会话互斥/20ms 节奏/帧确认）；灯光复用调试域统一出站（PlatformRequestDispatcher：Schema 门禁）；
   页面/图片/Canvas 复用显示命令服务（DisplayCommandService）+ 业务侧图片转换（IndexedImageEncoder
   转 public）；上传音频解码复用 ffmpeg 转换件（AudioConversionService 转 public 并加 bytes 入口）。
   agent 包只补三样：设备归属校验、意图级参数规整、审计。
2. **账号身份**：开发期沿用既有机制（JWT 或 X-Space-Id → GlobalContext 租户）；设备归属读
   `sdui_device.owner_user_id`，在线态只认 v2 连接注册表。凭据签发待设计文档 §6 后续定。
3. **审计**：每次操作（含失败）落 sdui_agent_access_log：时间/账号/设备/操作/入口(http|mcp)/
   ok/error/reason/参数摘要（文本截断、二进制只记字节数，不存凭据与二进制）。审计写入失败不阻断操作返回。
4. **能力档案的操作集**：固定七类意图，按设备 Schema 判可用（复用 CapabilityPackaging 包装判据 +
   feedback.rgb.set/off 声明检查），不把音量/亮度等透传命令列进第一阶段清单。
5. **原子 Canvas 发送修正**：真机测试后的代码检查发现非阻塞最新帧队列会在 close 时丢弃末帧。
   原子动画现已改用有界同步逐帧发送，确保末帧写入连接后再 close；实时调试队列保持原有语义。

## 真机测试补充

见 [MCP 真机测试与修复记录](MCP_REAL_DEVICE_TEST.md)。首轮已经遍历工具与五类页面，
提示音、RGB、图表与结束状态页获得成功响应；语音、部分显示请求超时，Canvas 因设备离线未完成。
已修复页面字段契约、独立菜单渲染、音频错误码与活动时间、提前超时和原子 Canvas 末帧发送问题，
编译通过并重启后端。修复后能力契约查询已验证；声音与画面的物理效果、超时原因仍待真机复测。

## 4. 端到端验证证据（L3：平台 + 模拟器 + curl）

环境：`./mvnw spring-boot:run --server.port=18080 --spring.ai.mcp.client.enabled=false` +
`python3 -u docs/sdui/terminal/lcd085_platform_simulator.py ws://localhost:18080/ws/sdui/v2 --device-id LCD085-SIM-001`，
设备认领给 admin 账号。

| 用例 | 结果 |
| --- | --- |
| GET devices | `{id, name:"桌面终端", online:true, profileId:cap_f39e838920e2156505dc5924, summary:[灯光,文字播报,提示音,音频播放,页面,图片,Canvas]}` |
| GET profiles/{profileId} | 7 项 operations 齐全，sectionTypes 五类，confirmation 逐条写明 |
| tone double | 200 `{bytesSent:15874, framesSent:18}`；wire：start→18×0x12→stop ✓ |
| speak 中文文本 | 200 `{bytesSent:111144, framesSent:127}`；TTS 合成→下行 ✓ |
| play_audio mp3 | 200 `{bytesSent:44100}`（ffmpeg 解码路径）✓ |
| play_audio wav(22050/mono/s16) | 200 `{bytesSent:22050}`（WAV 直取路径）✓ |
| light r255/g40/b0/b80 | 200，wire `feedback.rgb.set` 参数正确 ✓ |
| light/off | 200，wire `feedback.rgb.off` ✓ |
| light r=300 | 400 `invalid_value`（"r 必须在 0～255 之间"）✓ |
| page status_section | 200，wire `display.section.set` 字段正确 ✓ |
| image PNG | 200 `{frameBytes:8192}`，wire begin(128×128,4bits,16色)→0x21 8193B→end ✓ |
| canvas 2 帧 fps=5 | 200 `{frames:2}`，wire open→0x22→close ✓ |
| 未知设备 | 404 `device_not_found` ✓ |
| 匿名（其他租户）操作 | 404 `device_not_found`（租户隔离成立）✓ |
| 非法 sectionType | 400 `unsupported` ✓ |
| 不可解码图片 | 400 `invalid_value` ✓ |
| 停模拟器后 tone | 409 `device_offline`；设备列表 online=false 且 profileId 不变；profile 离线仍 200 ✓ |
| MCP initialize/tools/list | 10 工具齐全 ✓ |
| MCP list_devices / speak / show_image(base64) / set_light | 全部 ok；speak 下行 84 帧 ✓ |
| MCP play_tone 非法取值 | `isError=true`，invalid_value ✓ |
| 审计 | 每次调用（含失败与 MCP 入口）落库，账号/设备/操作/结果/参数摘要齐全 ✓ |

回归：全量测试 468 项，仅 2 项既有失败（DbCrawlerV4ApplicationTests 引用 V7 已删的
business_version 列、BusinessDefinitionApplicationServiceTest 的 NPE——均为本轮开发前
工作区已存在的失败，与本次改动无关）。编译通过。


## 2026-10-12 独立 Agent Token 升级

接入页现在使用独立 Agent Token 导出，不再将登录 JWT 放进接入包。登录后生成 Token，复制 MCP 配置或下载接入包；已有 Token 可查看创建时间、撤销。明文仅生成响应及当前页面内存中存在，刷新后不能重新读取；需保存导出包，丢失时生成新 Token 并撤销旧 Token。

Token 长期有效直到撤销，覆盖账号全部终端，无设备级权限配置。数据库只保存 SHA-256 哈希，使用随机 256-bit 密钥。新增 Flyway V15 创建 sdui_agent_token 表；撤销删除记录，后续调用立即失效。

管理 API（仅登录 JWT）：GET/POST `/api/v1/sdui/agent-tokens`，DELETE `/api/v1/sdui/agent-tokens/{id}`。Agent Token 使用相同 Authorization Bearer 头，仅可访问 `/api/v1/sdui/agent/**` 和 `/api/v1/sdui/mcp/agent`，不能签发凭据或调用其他管理 API。原子能力入口要求认证，不再接受匿名 X-Space-Id 作为身份。无效/过期凭据返回 401。

验证：后端编译、前端 build:test 通过；实际服务验证 Token 生成、设备查询、范围外调用 403、缺失/无效凭据 401、撤销后 401，测试 Token 已撤销。开发热重载曾因迁移版本号冲突失败，修正为 V15 后迁移成功。

新增标准 MCP SDK 检查脚本：

```bash
uv run scripts/sdui-agent-mcp-check.py
```

默认读取 `.local/agentnexus-token`，可用 `--token-file` 指定导出后保存的独立 Token，`--url` 指定 MCP 地址。只读检查初始化、工具发现、设备列表与按 profileId 去重查询档案，不播放声音或更新显示。固定 mcp SDK 版本 1.26.0；首次运行 uv 下载依赖。

已用临时独立 Token 实测该 SDK 流程通过：协议 2025-11-25，10 个工具，002 在线、001 离线，两台共用同一能力档案。SDK 验证不等于模型自主选工具的端到端验收；当前对话未动态注册这个 MCP 服务，后者仍需在实际 Agent 客户端加载导出配置后进行。

现存 `.local/agentnexus-token` 是此前开发测试使用的登录 JWT，未自动替换，避免撤销测试凭据后破坏本地脚本。需要长期运行时，将接入页新生成的独立 Token 保存到该文件；内存诊断脚本使用 debug API，须继续使用登录 JWT，可通过两个脚本的 --token-file 参数分别指定文件。

## 2026-10-12 控制命令与契约示例

新增 set_volume、set_brightness、show_idle 的 HTTP/MCP 入口，共用原有鉴权、能力门禁、分发与审计。MCP 工具总数由 10 增至 13，按设备实际 Schema 决定操作可用性。show_idle 是普通等待文本页，不使用 business.reset；当前协议不能保证立即停止扬声器播放，本次不虚构 stop_audio 工具。

档案 operations 新增 HTTP 绑定、MCP/HTTP 示例和文件输入说明；surface.ui 新增按支持类型过滤的五类最小示例、UTF-8 字节单位和显示语义。MCP 补充 text 长度与 frames 数量约束，整数参数拒绝小数，输入错误附带稳定结构化错误。接入包使用说明同步更新。契约内容变化会生成新的 profileId。

详见 [调用契约与示例](AGENT_CALL_EXAMPLES.md)。

验证：后端 compile、前端 build:test 通过；实际服务查询返回 13 工具、3 项新增控制及 5 类页面示例。MCP 音量负值、小数和亮度超范围均返回 invalid_value；真机音量设为 0、显示等待页均取得成功确认。未播放音频、未调整实际屏幕亮度；画面物理效果未人工验收。

## 后续升级替代说明

2026-10-12 的 Canvas 语义和契约重设计已实施，最新接口以 [Agent 原子能力升级](../2026-10-12/AGENT_ATOMIC_UPGRADE.md) 为准：Agent play_canvas 已被 draw_canvas / preview_canvas 替代，Canvas 改用 JSON 自由绘制；历史上传帧说明仅是旧版本记录。
