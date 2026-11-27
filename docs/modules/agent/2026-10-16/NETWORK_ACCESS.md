# Agent 公网接入与前端对接要求

## 后端安全策略

除 `POST /api/auth/login`、`GET /` 和 `GET /ws/sdui/v2` 的 WebSocket Upgrade 外，所有请求默认要求认证。Swagger、执行记录、静态调试页和管理 API 不再匿名开放。错误分发仅用于输出错误，不开放新的 HTTP 路径。

账号由认证身份确定，`X-Space-Id` 不再用于选择账号。Agent Token 仅可访问设备操作入口，以及签发时授权的业务编辑、部署入口；不能管理 Token 或读取接入配置。

外部业务触发 API 现在也要求平台登录 JWT，仍须通过请求体内的 EXTERNAL 凭据校验；执行记录查询要求 JWT。这些入口本阶段不对公网开放。终端 WebSocket 沿用现有设备协议，本次不增加设备身份认证。

## 后端指定导出地址

配置项 `sdui.agent-access.public-base-url`，环境变量 `SDUI_AGENT_PUBLIC_BASE_URL`，默认 `https://sdui.wavelets.cn`。仅接受 HTTPS，不接受用户名密码、query 或 fragment；可包含反向代理路径前缀。无效配置导致启动失败。地址不从 Host、Forwarded、浏览器地址或局域网地址推断。

登录 JWT 调用 `GET /api/v1/sdui/agent-access/config`，返回标准响应：

```json
{
  "code": 20000,
  "message": "Success",
  "data": {
    "serviceRoot": "https://sdui.wavelets.cn",
    "mcp": "https://sdui.wavelets.cn/api/v1/sdui/mcp/agent",
    "http": "https://sdui.wavelets.cn/api/v1/sdui/agent",
    "authoringHttp": "https://sdui.wavelets.cn/api/v1/sdui/agent-authoring",
    "deploymentHttp": "https://sdui.wavelets.cn/api/v1/sdui/agent-deployment"
  }
}
```

前端同步要求：

1. 进入 Agent 接入页后通过局域网管理 API 读取此配置。移除服务根地址编辑框与浏览器地址推导，改为只读显示后端地址。
2. 复制 MCP 配置、ZIP 中的 mcp.json、http.json 和全部说明文件，直接使用响应中的端点，禁止再自行拼接或覆盖地址。
3. 配置加载失败时禁用复制与导出并显示错误，不回退局域网地址。
4. 接入包只导出一个 MCP 服务，使用响应中的 `mcp` 地址和当前用户 Token。业务编辑与自动化执行默认启用；通过统一 MCP 的 `nexus_discover` 发现操作，不再导出独立 authoring/deployment MCP。
5. 管理请求携带登录 JWT；不发送 X-Space-Id 作为身份。执行记录、外部触发等原匿名请求也须更新认证。

## 公网边界与部署

本阶段公网只开放 Agent HTTP/MCP 和现有终端 WebSocket，管理前端及登录、Token 管理、接入配置、Swagger 均不通过公网代理开放。局域网前端继续直连/开发代理访问 Mac 后端并使用 JWT。

现有链路：域名 → VPS OpenResty → VPS 7777 → frp → Mac 127.0.0.1:8080。仓库提供 `ops/nginx/sdui-agent-only-locations.conf` 及其 upstream include，供现有 HTTPS server 使用，尚未应用到 VPS。部署前核对实际 OpenResty include 路径，不要叠加旧的 catch-all 或根路径 location；使用 nginx/OpenResty 的配置检查命令通过后再 reload。

必须同时限制 VPS 7777：frps 设置 `proxyBindAddr = "127.0.0.1"` 或通过防火墙阻止公网访问该端口，否则仍可绕过域名路径白名单。该 frps 选项会影响其他 TCP 映射，变更前检查其他代理用途；按需使用端口防火墙单独限制 7777。

HTTP 80 不转发 Agent API；应跳转 HTTPS。若现有终端仍使用 ws:// 根路径，保留该 WebSocket 转发，其他 HTTP 请求跳转 HTTPS；不要直接把 80 的整套 API 转发到后端。保留证书续期所需的 ACME 路径。

部署后验证：Agent 无 Token 为 401、有效 Token 可查询设备、无对应 grant 为 403、撤销后为 401；公网管理/登录/文档路径为 404；公网 7777 不可达；局域网管理登录与配置读取正常；真实终端 WebSocket 可重连。32m 上传上限需与后端实际限制及业务文件大小核对。

本次仅修改代码与部署模板，不重启 Mac 服务，也不修改 VPS。后端默认鉴权不能替代公网代理白名单：即使携带平台 JWT，公网管理路径也应由 VPS 拒绝。
