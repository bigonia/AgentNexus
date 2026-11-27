# 2026-11-05 平台接入

依据：[平台接入指南](../../tmp/20261105.md)。终端详细契约和测试 Schema 来自 SDUI-ESP32-S3 的 `28c6569a2d4ad02fc4cee0302c104856e1c2a959`，仅读取该版本内容，没有改动、编译或刷写终端仓库。

本次平台实现覆盖双 Schema、普通图片、SD 图片及 Lua 资源、原生主题、RGB 和播放替换。用户随后要求设备离线期间先做离线开发和验证，因此下文明确区分实现、离线检查和已观察的设备回执；不能据此宣称全部硬件验收通过。

## 1. 连接与能力

- 协商 lcd085.v3 / Command Schema 8 / UI Schema 3，不再确认旧版协议。
- 两份 Schema 独立按 hash 缓存，原始字节校验长度与 SHA-256；等待 device.ready 后才开放普通请求。
- 修复旧出站路径只接受 UI Schema 2 的限制。普通图片的 encoded_image 上限与 Canvas 索引上限独立投影。
- 重连使用新连接代次；旧 RAM 图片传输失效，旧事件不能推进新会话。

## 2. 普通图片与 Canvas

普通图片不再使用索引色帧。平台查询 display.info，按实际宽高裁切/缩放/合成背景，发送不透明静态 PNG/JPEG。调试台提供完整显示、裁切填满、平铺、缩放、位置和背景设置；圆屏预览加圆形遮罩。业务及 Agent 的直接图片展示默认等比缩放并合成白色背景。

图片 begin 携带 format、size、width、height、transfer_id 及可选 scene_id；0x21 的每块包含 16 字节身份、小端 offset、小端长度和最多 4096 文件字节。每块等待进度确认，丢失事件使用新请求查询 status，最后等待 displayed；begin ACK 和 receiving/decoding 不改变平台记住的旧画面或规则组。错误、取消、异常 offset、旧连接和错误 origin 均不能提交成功快照。

display.image.end 省略 body，只取消未完成接收。正常显示不再发送 end。工作线程和排队数量有界，同设备只允许一个接收任务，整体等待有时限。取消平台 future 会停止生产并清理已接受的接收。

Canvas 保留 0x22 完整 packed-index 帧、RGB565 调色板和平台帧率控制，不使用图片分块头。主视图快照保留成功显示的文件及 scene_id；SD 图片也纳入恢复路径。

现有调试 API 新增：

```text
POST /api/v1/sdui/debug/{deviceId}/view/image
Content-Type: application/octet-stream
body: 已适配的完整 PNG/JPEG 文件
```

原有 view/frame 和 view/complete 用于 Canvas；图片经单次文件上传路径完成 begin、分块确认和 displayed 等待。

## 3. SD 公共资源

当前新写入类型为 png、jpeg、lua_ui、pcm_s16le，使用完整 64 字节 SDR1 头和 payload 的 SHA-256。

- PNG/JPEG：SDR1 类型 4/5，宽高写入偏移 12/14，16–63 全零，payload 为原文件，最多 1 MiB、单边最多 512。
- Lua：类型 3，12–63 全零，1–65536 字节 UTF-8 源码；拒绝 NUL、无效 UTF-8 和字节码。
- 音频：类型 2，22050 Hz、单声道、S16LE；既有 WAV/MP3 入口继续转换 PCM。
- 原图片文件不再量化，预览直接返回 PNG/JPEG 文件字节，Lua 提供文本预览。

离线工具：

```sh
python3 scripts/package_image.py ready.png ready.sdr --width 128 --height 128
python3 scripts/package_lua_ui.py examples/lua_ui/main.lua ui.sdr
```

通用资源库上传要求图片预先适配。新增按设备归属的上传入口，管理员操作其他用户设备时不会把素材放进管理员自己的资源库：

```text
POST /api/v1/sdui/devices/{deviceId}/resources/upload
multipart: type, file
```

该入口复用同一资源摄取服务；原始图片会查询目标屏幕后适配，已经适配好的不透明 PNG/JPEG 保留原字节。返回资源详情后，调用既有 resource-imports 启动同步。调试台已提供上传及进度显示；接收、查询、恢复和 commit 复用公共 SD 传输。只有 complete 才允许后续显示或选择 Lua。

数据库迁移 `V36__encoded_images_and_lua_resources.sql` 更新资源类型写入约束。历史索引资源行不自动删除，新代码不提供旧编码上传/消费通道；需要重新导入普通图片。约束使用 NOT VALID 保留历史行供显式清理，同时立即限制新写入。

## 4. Lua UI

```text
GET  /api/v1/sdui/devices/{deviceId}/lua-ui
POST /api/v1/sdui/devices/{deviceId}/lua-ui/select  {"sha256":"..."}
POST /api/v1/sdui/devices/{deviceId}/lua-ui/disable
```

选择前检查当前有效的资源清单、资源类型和存储 ready。select/disable 在请求发出前登记事件等待，支持结果事件早于 ACK；selected 只表示下次启动选择已保存，重启仍通过独立的既有重启操作执行。

status 同时查询当前连接的 Lua 状态与存储。只有 API 1、configured=resource、配置/启动 hash 一致、boot_complete=true、state=loaded、restart_required=false 且存储 ready，才返回 configuredResourceLoaded=true。loaded 仍不表示某一页 render 成功。原生菜单、图片和 Canvas 不经过 Lua。

调试台提供脚本选择、停用、显式重启、配置 hash 和本次启动 hash，以及加载/失败/等待重启状态。示例源码为 `examples/lua_ui/main.lua`。

## 5. 原生主题与 RGB

调试操作 debug.display.info 查询屏幕，debug.theme.apply 设置 background/primary/muted/accent 四个 RGB24 整数。范围、必填字段、额外字段和相对亮度对比至少 4.5 在平台校验，非法主题报告 invalid_config。主题只影响后续原生模板绘制，设置后需重发模板，重启恢复默认。

RGB 沿用五种模式和覆盖式 set/off，不新增终端优先级、排队或释放协议。设备能力仍按实际 Schema 和终端错误判定，不能以目录中存在命令推断某个板型具备 RGB。

## 6. 播放替换与录音互斥

新的网络 start 或 SD play 直接替换旧网络/SD 播放；移除重复网络 start 的 no-op 及替换前等待 stop/drain 的行为。新请求先撤销旧平台生产者，随后提交 start；PCM 发送、正常结束和异常取消均校验生产者版本，旧任务不能给新会话塞数据、发 stop 或清理新状态。

网络 stop 默认省略 body，表示排空输入；用户取消使用 immediate=true。debug.playback.status 查询 receiving/draining/idle，回执在 extra.playbackState。stop ACK 不表示实际播放完成。

SD 状态、stop 和历史作业按 origin_request_id 关联。迟到的 stop/idle/完成事件不能释放或覆盖新 owner。已被明确拒绝的开始请求恢复之前的本地占用；异步校验失败不恢复旧播放。重连恢复只允许占用空闲资源，不能打断新连接已开始的音频。录音继续互斥返回 busy，不建立播放等待队列。

## 7. 离线验证

```sh
./mvnw -DskipTests compile
./scripts/verify-platform-integration.sh
cd ../sdui-studio-web && corepack pnpm build
```

验证脚本仅编译并运行本轮契约与状态用例，不启动后端、不连接设备、不访问数据库、不录音或播放。它使用真实终端 Schema 测试夹具，覆盖图片分块、失败保留、状态丢失查询、取消、连接接管、异常 offset、播放交叉替换、旧生产者拒绝、迟到 stop、SD 占用恢复、资源封装/适配和 Lua 加载判定。

2026-11-06 已修复其他测试对已移除 Agent/设备管理接口和旧构造参数的引用，完整 `test-compile` 通过。离线验证脚本现使用标准 Maven `test` 生命周期，编译所有测试源码后只运行指定检查；这不代表全量测试均已运行。前端按仓库约定只做类型检查和构建，没有新增或运行前端测试。

2026-11-06 离线最终检查：后端编译通过，54 个相关契约/状态用例全部通过，前端 TypeScript 检查及生产构建通过。两个打包脚本输出的完整文件 size/hash 与此前实机导入产物一致。当前没有运行测试后端，也没有继续向设备发送请求。

V36 已在 PostgreSQL 临时表事务中验证：新类型可写、旧行保留、新 indexed_image 写入被拒绝，随后回滚；没有用该检查删除真实数据。

## 8. 已观察的实机回执与待联调

此前使用用户指定的唯一在线设备 sd1（1051DB398BD0），先取得 system.volume.set(value=0) 成功回执，期间没有触发录音，也没有发送非静音 PCM。

已观察到的回执：

- 当前双 Schema 为 8/3，屏幕 128×128、rect、safe_padding=4、max_image_bytes=1048576。
- PNG 和 JPEG 网络显示成功；49353 字节 PNG 的多块传输得到成功结果。
- 原生主题设置成功，低对比度主题在平台被拒绝。
- PNG SDR1（49417 字节）及 Lua SDR1（1561 字节）同步 succeeded，safe_offset 等于完整文件大小。
- SD 图片返回 source=sd_resource、匹配 origin_request_id 的 displayed。
- Lua select 和 disable 都取得 selected 回执；未据此标记脚本运行成功。

Lua 选择后的观察期间发生 websocket_close_1006，随后设备运行时长归零。已提交 disable 和显式重启请求，但没有取得可证明 Lua 重启加载/render 稳定性的完整验收证据；仅凭平台日志不能确定固件异常原因。用户随后明确要求设备离线期间只做离线开发和验证，因此不再重试真实设备请求。

待设备可用后继续验证：Lua 重启加载和错误回退、两板型/圆屏效果、SD 断电恢复、真实网络/SD 交叉打断和硬件尾音、菜单物理输入。录音提示音在终端源码中会临时设置独立音量，不能仅靠系统音量 0 保证静音，因此本次没有实机触发录音。录音互斥与播放替换的当前证据为离线状态验证，不是声学或硬件验收。

### 2026-11-06 启动修复

`spring-boot:run` 会先执行 `test-compile`；旧测试仍调用已删除的 `claimDevice`，并缺少工作流、用户令牌与 JDBC 依赖，导致启动前出现 16 项编译错误。测试已改用当前 `claimByCode` 和 MCP 入口，更新资源播放与控制会话的旧行为断言，没有恢复旧生产接口或跳过测试编译。

验证：完整测试源码编译通过；8 个受影响测试类共 50 项检查通过；macOS profile 实际启动成功，Flyway 与 JPA 校验通过。验证期间仅监听 `127.0.0.1`，未发送设备指令，完成后已停止验证进程。

### 2026-11-06 真机静默测试

当前在线设备 `1051DB3980E4` 的主题、Canvas、全零 PCM 网络替换与立即停止已验证；网络 PNG/JPEG 返回 `resource_limit`，SD 不可用，Lua 与 SD 音频互相替换待测。见 [本轮报告与回执](LIVE_2026-11-06.md)。本轮没有重启或刷写终端。

SD 设备后续上线：已补测网络/SD PNG、JPEG、SD→网络及网络→SD 全零音频替换。Lua select 与重启成功，但状态查询断连，加载仍未验收；disable 重试成功并已重启，音量保持 0。联调修复 Lua 断连/清单失效时返回 HTTP 500 的错误响应，5 项相关检查通过，详见同一真机报告的 SD 补测章节。

### Lua 正式部署流程

新增设备详情“设备界面”入口，替换调试工作台中的独立部署面板；持久化导入、配置、重启确认、加载核验、错误回执与回退记录。正式工作流继续使用 display.section，不使用调试占用。详情与验证边界见 [Lua 正式部署](LUA_PRODUCTION_DEPLOYMENT.md)。新增数据库迁移 V37 / V38。
