# MCP 接入配置复制与凭证重置

管理界面的“复制 MCP 配置”和“下载接入包”复用当前用户的有效 Token，不签发或重置凭证。刷新页面、切换用户或重新登录后，管理员仍可读取并复制相同配置。只有主动重置才替换 Token，原有客户端随后需更新配置。

凭证认证仍使用 SHA-256 哈希；可恢复原文使用 AES-256-GCM 加密保存至 `sdui_agent_token.token_encrypted`，以 Token ID 作为附加认证数据。`GET /api/v1/admin/users/{userId}/token` 仅对管理员开放，响应设置 `Cache-Control: no-store`；停用用户及失效凭证不返回原文。

加密密钥配置为 `agent.token-encryption-key`，未设置时从既有 `jwt.secret` 派生。密钥必须在重启和多实例之间保持一致；更换密钥前需安排凭证重置，不能直接用新密钥解密已有数据。不要把真实密钥提交到仓库。

Flyway V43 添加加密字段，不替换任何已有凭证。历史凭证仅有哈希，无法恢复原文，界面会提示主动重置一次；新建或重置后的凭证支持持续复制。

本次验证：后端 `./mvnw -DskipTests compile`；前端 `npm run build`（TypeScript 检查及生产构建）。未运行数据库迁移或真实客户端联调。

接入凭证默认启用全部用户级接入权限（业务编辑、自动化执行），不再提供高级权限勾选。Flyway V44 同步已有凭证权限，不改变 Token 原文、有效性及设备归属；管理员身份和用户资源隔离保持原有规则。

## MCP 端点与 403 排查

当前唯一的 Agent MCP 入口是 `POST /api/v1/sdui/mcp/agent`，使用 `Authorization: Bearer <用户 Token>`。创作、部署等操作均通过这个入口的 `nexus_discover` 发现，再由 `nexus_read` / `nexus_execute` 调用。复制配置或下载接入包时只需保留这一个 MCP 服务。

`/api/v1/sdui/mcp/authoring` 和 `/api/v1/sdui/mcp/deployment` 已移除。无 Token 请求被默认认证规则拦截为 401；有效用户 Token 请求这些地址会先被路径范围校验拦截为 403 `agent_token_scope`，并不表示当前 Token 缺少创作或部署权限。不要为这些地址重置 Token 或放宽鉴权；应删除客户端中的两个旧服务配置，改用统一入口。

本次通过控制器路由、鉴权过滤器及配置导出代码核对，未执行线上请求或重启服务。
