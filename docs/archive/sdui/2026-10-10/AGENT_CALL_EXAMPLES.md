# Agent 原子能力调用契约与示例

先调用 list_devices，选择设备 ID；对相同 profileId 仅查询一次 get_profile。工具清单是平台全集，设备档案 operations 才是目标设备支持的操作。执行时仍会校验归属、在线与当前能力。

2026-10-13 页面接入更新：在页面管理启用 Agent 场景，调用 MCP `connect_agent` 或 HTTP POST `/devices/{deviceId}/scene/enter` 显式接管并保存 `sessionId`。MCP 后续设备操作携带 `sessionId`；HTTP 携带 `X-Agent-Session-Id`。再次接管使旧 UUID 失效，无心跳。临时展示 3 秒恢复主页面；Agent 为主页面时保留最后内容。`release_agent` 或 POST `/devices/{deviceId}/scene/release` 主动释放。按钮交互已冻结，不再提供提问、按键查询工具。完整规则见[页面管理设计](../2026-10-12/AGENT_SCENE_DESIGN.md)。

每个 operation 现包含 toolName、params、confirmation、http（方法、相对路径、Content-Type）。非文件操作有 httpExampleBody 和 mcpExample；文件操作有 fileInput，说明 HTTP 字段与 MCP 编码。示例设备 ID 占位符须替换为查询得到的真实 ID。

## 新增控制

| MCP 工具 | HTTP POST（相对 /api/v1/sdui/agent） | 参数 | 行为 |
| --- | --- | --- | --- |
| set_volume | /devices/{deviceId}/volume | {"value":0} | 0～100，0 静音；不自动恢复旧值 |
| set_brightness | /devices/{deviceId}/brightness | {"value":50} | 0～100；不自动恢复旧值 |
| show_idle | /devices/{deviceId}/idle | 无 | 显示“提示 / 等待下一次操作”普通文本页 |

控制使用同一能力门禁、调试分发、成功/失败返回与审计。show_idle 需要 text_section，在已绑定的 Agent 前台替换画面，不清除业务配置、不停止业务后台运行。场景门禁阻止其他业务覆盖 Agent 前台。不是 business.reset，也不是终端系统待机页。

当前协议 audio.stop 是结束下行流，不保证中断已缓冲的声音；不提供名为“立即停止播放”的工具。音量 0 可静音，但不释放音频流或缓存。重启、配网、业务 reset 不在本次新增原子控制范围。

MCP 示例（tools/call 的 params）：

```json
{"name":"set_volume","arguments":{"deviceId":"1051DB3980E4","value":0}}
```

```json
{"name":"show_idle","arguments":{"deviceId":"1051DB3980E4"}}
```

HTTP 示例（将独立 Agent Token 保存在本地文件中）：

```bash
curl -X POST http://172.16.8.127:8001/api/v1/sdui/agent/devices/1051DB3980E4/volume \
  -H "Authorization: Bearer $(cat .local/agentnexus-token)" \
  -H 'Content-Type: application/json' -d '{"value":0}'
```

## 页面与菜单交互

show_page 的参数为 deviceId、sectionType、fields；HTTP POST /devices/{deviceId}/page 的 JSON 不含 deviceId。surface.ui.examples 仅返回该设备支持类型的示例 fields，surface.ui.sections 返回来自内部调试台同一目录的字段和限制。

以下均为完整 HTTP JSON 请求体：

```json
{"sectionType":"text_section","fields":{"title":"任务完成","text":"代码开发已完成"}}
```

```json
{"sectionType":"status_section","fields":{"title":"运行状态","value":"正常","description":"设备已连接"}}
```

```json
{"sectionType":"metrics_section","fields":{"title":"设备指标","items":[{"label":"温度","value":"25","unit":"C"},{"label":"进度","value":"80","unit":"%"}]}}
```

```json
{"sectionType":"chart_section","fields":{"title":"变化趋势","points":[0,10,5,20]}}
```

字符串 min/max 按 UTF-8 字节计：标题最多 64 bytes、文本正文 1～240 bytes、状态值 1～64 bytes、说明最多 128 bytes。中文通常每字 3 bytes。metrics 2～4 项，chart 2～32 个 int16 点，menu 1～5 项；子字段边界以 sections 为准。优先短标题和短正文，合法长度不保证全部在一屏可见。整屏替换，不追加、不局部更新。

## 文件类与结果

HTTP 使用 multipart：音频、图片字段 file，Canvas 有序多文件字段 files 并带 fps。MCP 使用原始文件字节的标准 base64（无 data: 前缀），字段分别 audio、image、frames；frames 为 1～120 项数组，fps 为 1～30，默认 10。不要求预先上传资源。

成功表示该操作的终端确认点，不保证声音已播放完或业务已完成。按 error 判断错误，不解析中文 reason；MCP 还需检查 isError。默认串行等待返回，修改音量或亮度后由调用方决定是否恢复。

档案内容增加示例和控制项后 profileId 会变化，这是契约更新的正常表现，缓存应按新 ID 重新读取。

> 2026-10-12 更新：Canvas 文件上传/播放契约已替换为 JSON 自由绘制，最新调用与预览见 [升级方案和示例](../2026-10-12/AGENT_ATOMIC_UPGRADE.md)。音频和图片仍为一次 multipart 提交。
