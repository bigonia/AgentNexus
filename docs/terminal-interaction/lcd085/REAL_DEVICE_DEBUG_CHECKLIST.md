# LCD_085 真机联调清单

测试由平台侧主导：我负责服务状态、协议探测、调试接口操作、日志与责任归因；只有需要物理观察或按键时，才请你协助。平台修复尚未部署时，不要用默认页失败判断终端版本。

当前联调设备 `1051DB398BD0` 已在线；我已确认公网根路径 Upgrade 返回 `101`，通过只读接口确认默认 Section 快照，并主动重推同一默认页，平台收到成功结果；你已确认屏幕显示正常。

## WebSocket 握手失败（HTTP 101 后终端报 Upgrade header 错误）

ESP32 日志若同时出现 `esp_ws_handshake_status_code=101` 和 `Error read response for Upgrade header`，表示它收到了 Switching Protocols 状态，但无法解析有效的 `Upgrade: websocket`。这发生在 SDUI 命令处理前，不应据此修改 RGB 或业务命令。此前仅确认公网返回状态码 `101`，没有保存完整响应头，因此不足以排除代理响应头问题。

终端目标地址保持标准域名根路径 `http://sdui.wavelets.cn/`（设备 WebSocket 使用 `ws://sdui.wavelets.cn/?deviceId=<设备标识>`）。公网代理应将根路径 WebSocket Upgrade 转发到 AgentNexus 应用的 `/ws/sdui/v2`，同时保留 query 和完整 Upgrade 握手响应头；普通 HTTP 根路径可以按站点策略重定向，但不能让 WebSocket Upgrade 请求收到 301/302。先探测公网地址，再从代理主机直连应用 upstream 执行相同请求：

```bash
curl --http1.1 -kisS --max-time 5 \
  -H 'Connection: Upgrade' \
  -H 'Upgrade: websocket' \
  -H 'Sec-WebSocket-Version: 13' \
  -H 'Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==' \
  'http://sdui.wavelets.cn/?deviceId=<脱敏设备标识>'
```

正常响应应为 `101`，并含 `Upgrade: websocket`、`Connection: upgrade`、`Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=`。若应用 upstream 正常、公网响应缺头，检查 TLS 终止处的 Nginx/OpenResty、CDN、网关或响应过滤规则；若 upstream 也异常，逐个核对命中的应用实例与版本。关联同一时间的代理 access/error log、upstream 状态和应用 `v2 设备连接已建立` 日志。

Nginx/OpenResty 的根路径 WebSocket location 应将 Upgrade 请求代理到应用 `/ws/sdui/v2`，并保留原 query。示例（普通 HTTP 根请求的跳转规则须放在独立 location/条件中，不能命中 WebSocket Upgrade）：

```nginx
location = / {
    proxy_pass http://agentnexus/ws/sdui/v2;
    proxy_http_version 1.1;
    proxy_set_header Host $host;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_read_timeout 3600s;
    proxy_send_timeout 3600s;
}
```

Nginx `proxy_pass` 不另写 URI 变量时会保留原 query 参数。公网检查必须确认 Upgrade 请求没有被 HTTP→HTTPS 重定向拦截；若希望普通 HTTP 页面跳转 HTTPS，应让重定向只处理非 Upgrade 请求。仓库应用在 `/` 与 `/ws/sdui/v2` 都由同一 Spring WebSocket handler 完成握手，不手工生成 `101` 响应。当前运行环境不是公网代理节点，仓库也没有生产代理配置，尚不能直接改远端 OpenResty。

## 联调前

- [x] 当前运行平台已验证根路径 WebSocket、Section wire 转换；重复 `device.ready` 幂等由单测覆盖。
- [ ] 终端保持标准域名根路径 `ws://sdui.wavelets.cn/?deviceId=<设备ID>`，由公网代理映射至应用 `/ws/sdui/v2`；保留现有设备 ID，不要在日志或截图中公开完整 MAC/凭据。
- [ ] 记录平台版本/启动时间和终端固件版本；清楚标出本次重连的时间点。

## 由平台侧执行

- [ ] 本机 upstream `/ws/sdui/v2` 与公网根路径都核对完整 Upgrade 响应头；旧记录仅验证根路径返回状态码 `101`，不能证明响应头完整。此前公网 HTTP 返回 OpenResty `301`，必须确保 Upgrade 请求不被重定向。
- [x] 查询设备在线状态、业务状态与主视图快照；查询为只读。
- [x] 经调试接口重推当前默认页，收到成功结果；该操作不改业务配置。
- [x] 你已确认设备实际显示默认页。
- [x] 用平台调试接口尝试下一条 `text_section` 显示链；平台在下发前按设备能力拒绝 `unsupported`（`设备未声明支持 Section 类型: text_section`，`reachable=false`），没有向设备写入。
- [x] 核对 Schema 原文：数据库快照非空，命令与 UI Schema 分别包含 requests/binding/responses、templates/indexed_surface；终端提供的完整 SHA-256 与快照内容一致。终端补充 `business.reset` 后，command hash 更新为 `f73ff79c…`，UI hash 保持 `772a6af3…`。
- [x] 定位平台能力投影缺陷：旧解析器把 `requests` 对象数组和 `templates` 对象数组当字符串数组，并读取不存在的顶层 `triggers`；实际触发器在 `binding.trigger`。因此 API 错报 requestable、trigger、template 为空，导致 `text_section` 下发前被平台误拒。已修正解析器并新增真机 Schema/hash 回归测试；需部署后再查在线设备能力摘要并继续链测。
- [x] 终端已补充并声明 `business.reset`；平台能力摘要现在为 22 actions、9 triggers、5 templates，且 reset 为 requestable。
- [x] 真机发送 `business.reset` 收到成功 ACK（`ok=true`，reachable=true）；设备此前无活动业务配置。reset 后屏幕主视图被清空，平台重新下发设备默认页并收到成功 ACK。
- [x] 真机 UI 模板链：`status_section`、`metrics_section`、`chart_section` 下发均收到 ACK；每项测试后恢复默认页。
- [x] 真机 `menu_section` 收到 ACK，现场确认菜单实际显示；测试 token 的交互上报到达平台，但因未签发业务 token 被安全丢弃（符合预期）。
- [x] 真机 Image 链：16×16、2 色 `display.image.begin` → 32 字节索引帧 → `display.image.end` 均成功；完成后恢复默认页。
- [x] 真机 Canvas 链：16×16、2 色 `display.canvas.open` → 32 字节帧 → `display.canvas.close` 均成功；完成后恢复默认页。
- [x] 真机 Audio 控制生命周期：首次 `audio.start` ACK 成功，但平台原 `audio.stop` 空 body 得到 `invalid_request`，平台流留在 ACTIVE；按接入指南修正为 `{direction:download}` 后重测，start/stop 均 ACK，平台状态收敛到 IDLE/`stopped`，0 PCM bytes。只验证控制与清理，尚未播放 PCM/验证声音。
- [x] 上述链测后当前连接诊断仍为 `rejectedEnvelopes=0`、`droppedBinaryFrames=0`、`droppedCanvasFrames=0`，设备在线且最终主视图为默认页。
- [x] 按键绑定和上报链通过：平台下发 `debug-keys` 场景、激活关联视图均收到 ACK；终端日志显示 PLUS/PWR `short_press` 均命中 binding，`platform.interaction.report sent=1` 且 response `result=ok`。平台在对应时间收到两条上报并记录未登记诊断 token（预期安全丢弃，未触发业务）。
- [x] 终端按键日志确认物理映射：`plus` 和 `pwr` 都产生 `short_press`；`boot` 短按执行固件保留关屏操作（`button.boot.down` 无业务 binding），不在当前 v2 声明 trigger 中。
- [x] RGB 响应端到端通过：`button.plus.short_press` 命中 `debug-rgb` binding，终端记录 `feedback.rgb.set` 执行 `result=ok`，现场确认红灯点亮。平台场景与视图 ACK 均成功；此前未观察到绿灯的问题已通过本次独立红灯测试排除为当前阻塞。
- [x] 测试结束后执行 `business.reset` 收到成功 ACK，并重新下发默认页成功；当前无活动业务配置，诊断场景已清除。
- [ ] 遥测尚未确认恢复：当前连接未见 `invalid_envelope` 增量，但遥测历史表最新记录仍停留在 2026-06-25；需要观察新心跳是否被平台持久化，不能仅凭拒绝计数为零判断通过。
- [x] 查遥测日志：设备仍以约 30 秒间隔发送无法解码的 envelope，current-connection `rejectedEnvelopes` 计数继续增长。
- [x] 终端上报的 Schema 已声明当前实际模板、PWR/PLUS trigger 与 `business.reset`；UI 模板、Image/Canvas、按键报告链已完成真机验证。

## 按键链测试命令的生命周期

- `business.scenes.replace` 是状态替换命令：成功后新场景持续生效，直到下一次全量替换或 `business.reset`；不是按一次就自动失效。
- `display.section.set` 会改变当前主视图；携带 `scene_id` 时同时激活对应场景。后续新视图、reset 或连接初始化可能替换/清除它。
- `business.reset` 执行一次清理并移除业务场景/状态；测试结束后已显式 reset，再恢复默认页。
- 按键本身是终端本地事件。终端只有执行 binding 中配置的 `platform.interaction.report` 时才向平台上报业务 token；平台不会自动收到每次按键原始事件。

## 发给终端开发的关键日志需求

目前已有原始 `Button input` 日志。请补齐下列少量关键节点，目标是定位失败发生在哪一端；每条事件一行即可，不打印完整 Schema、配置、音频内容或遥测 payload，也不要逐帧打印 Binary 日志。

| 链路 | 建议记录字段 |
|---|---|
| 连接/能力协商 | 连接建立/断开原因；协议版本；Command/UI hash（短前缀）；`device.schemas.ready` 校验结果/错误码；ready 状态 |
| 请求与 ACK | 请求 `id`、`name`、成功/失败、错误码、耗时；终端发给平台的 result/event 也记录 name 与处理结果。不要重复打印 body |
| 业务配置/激活 | `business.scenes.replace` 成败、scene 数量/ID；`display.*` 携带 `scene_id` 时记录该 scene 是否存在并激活；`business.reset` 清理成败及清理项摘要 |
| 按键与本地响应 | 物理键、归一化 trigger、active scene、binding 是否匹配；匹配后逐项记录 response action 执行成功/失败。特别标明 `platform.interaction.report` 是否发送、失败原因；token 脱敏 |
| UI / Image / Canvas | Section 的 template type 和 scene 激活结果；Image/Canvas 只记录 begin/end、尺寸/色板、期望/实际总字节数、完成/失败原因，不逐帧输出 |
| Audio / 系统命令 | start/stop/reboot 等命令的 ACK/错误码；音频仅记录格式、总字节数、结束原因，不记录音频内容 |
| 遥测 | 事件名、解析/校验成功或拒绝原因、必要的字段名；值只在定位所需时脱敏抽样，避免周期心跳刷屏 |

按键日志示例：

```text
SDUI scene replace: ok=true scenes=1 ids=[debug-keys]
SDUI scene activate: scene=debug-keys active=true
SDUI binding match: key=plus trigger=button.plus.short_press scene=debug-keys matched=true
SDUI response: action=platform.interaction.report result=sent token=debug-key-***
```

建议正常路径用简短 INFO/DEBUG，失败用 WARN；不要为每个 Binary 帧或周期状态持续打日志。本轮按键日志已覆盖配置、场景激活、trigger 匹配、response 执行和平台收到上报各阶段，无需为按键链重复补日志；其它业务链后续可按表逐项验证。测试结束已 reset 并恢复默认页。

## 一次干净重连

| 检查点 | 正常表现 | 异常归属与下一步 |
|---|---|---|
| WebSocket 接入 | 服务端出现设备连接日志，紧接着收到 `device.hello` | 未出现连接日志：我先查服务端/隧道探测，再判断是否需要你重连；已连上但没有 hello：请终端开发检查握手后的首条 v2 消息 |
| 能力协商 | `device.schemas.ready` 获终端确认，随后进入业务可用状态 | 服务端明确记录下发请求且终端返回错误：对照终端开发确认的协议版本、Schema/hash 与错误码 |
| 能力声明 | 平台解析 Schema 后可见 requests、触发器和 UI templates | 已复查终端更新后的 Schema 与平台投影；`business.reset` 已声明且真机 ACK 成功。平台解析器字段形状缺陷已修复 |
| UI / Binary 显示 | 支持模板 Section、Image 和 Canvas 主视图互斥切换 | status/metrics/chart 和 image/canvas 真机 ACK 已通过；终端屏幕视觉效果仍可由现场观察补充确认 |
| Audio 控制 | `audio.start` 成功后用 `audio.stop{direction:download}` 正常结束 | 首次暴露平台 stop body 漏字段；修正后真机 start/stop 均成功、stream 归零。PCM 数据发送及可听效果待测 |
| 本地按键绑定 | 有效 scene 激活后实体按键执行 binding response；report response 到达平台 | PLUS/PWR binding 命中、interaction report 到达平台及 `feedback.rgb.set` 红灯效果均已通过真机验证 |
| 默认页 | 终端显示“设备已就绪 / AgentNexus / 尚未安装业务”；`display.section.set` 收到成功结果 | 服务端发送的 body 应是 `type: text_section`，并包含平铺的 `title`、`text`。若实际 body 正确仍回 `invalid_request`，将固件版本、body 和错误码反馈终端开发 |
| ready 幂等 | 同一连接重复 `device.ready` 最多触发一次初始化；重复项应被平台忽略 | 若出现多次实际初始化/多次默认页命令，反馈平台侧继续查状态并发时序 |
| 遥测心跳 | 观察终端当前实际上报的 JSON 与平台解析结果 | 若仍是 `topic/device_id/payload` 且报 `invalid_envelope`，这是终端与当前 v2 接收协议不一致；把固件版本、完整字段结构（值可脱敏）和频率反馈终端开发。不要自行假定遥测事件名或字段映射 |
| 屏幕交互 | 我先通过平台发起目标显示/业务操作；只有需要实体输入时才请你按一次指定按键 | 终端有上报但平台无对应事件日志：提供上行原始 envelope；平台已收到事件但行为不符：按业务部署与运行日志定位平台 |

## 请发给平台侧的最小信息

1. 本次重连时间、平台版本/是否包含最新修复、终端固件版本。
2. 从“设备连接”到首次默认页结果的连续服务端日志（约 10–20 秒），保留请求名、结果码和 envelope 结构；设备标识可部分脱敏。
3. 终端当前屏幕表现，以及是否执行过按键/业务触发。
4. 若有错误，附终端侧对应时间的错误码和实际请求/响应结构；密钥、完整 MAC、Wi-Fi 凭据请先删去。

平台会据此区分：入口/握手、服务端下行 body、终端 ACK/解析、终端上行 envelope、平台业务处理。终端侧协议不匹配会整理成可直接转交终端开发的反馈；不在字段/语义未确认前添加猜测性兼容。
