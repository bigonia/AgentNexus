# HTTP API 参考

## 权威契约

启动应用后访问 `/swagger-ui.html`。它是 HTTP API 的权威契约，包含请求模型、响应模型和当前可用操作；本文件仅提供稳定的分组入口，避免重复维护每个字段。

大部分接口返回 `ApiResponse<T>`。SSE 接口返回 `text/event-stream`，个别历史接口的返回包装可能不同，应以 OpenAPI 和控制器声明为准。

## API 分组

| 前缀 | 职责 |
| --- | --- |
| `/api/auth` | 登录、登出和当前用户信息。 |

个人中心可直接导出当前登录 JWT 作为 Agent 调用 Token。导出文件包含 `Bearer` Token、账号名、角色和 JWT 中的过期时间；调用时设置 `Authorization: Bearer <token>`。它复用当前账号身份和权限，有效期与当前登录会话一致，不提供独立创建、细粒度授权或撤销功能。
| `/api/v1/sdui/devices` | 设备认领、遥测、连接日志与设备状态。 |
| `/api/v1/sdui/capabilities` | 单设备 v2 Schema、action、trigger 与同步状态。 |
| `/api/v1/sdui/board-types` | 已完成能力同步的板型汇总，以及代表设备的 action、trigger 目录。 |
| `/api/v1/sdui/catalog` | 全局 trigger/action/Section 静态目录。 |
| `/api/v1/sdui/businesses/{id}/diagnostics` | 业务定义校验、编译预览、界面引用与屏幕推导；`/api/v1/sdui/actions` 提供动作契约和 provider 目录。 |
| `/api/v1/sdui/ai/apps` | 已成功安装的应用/设备实例只读视图；列表按设备返回冻结版本与用途描述，实例返回冻结配置、在线状态、目标设备及外部触发目录，不暴露草稿；`/{businessId}/export` 生成含 `POST` 外部触发 endpoint、`GET` run 查询 endpoint、触发值目录、`X-Space-Id` 租户作用域的静态模板，EXTERNAL 凭据留空待填。调用方可用可选 `Idempotency-Key` header 安全重试。目录读取使用账号 JWT；触发使用部署签发的 `EXTERNAL` 凭据；目标环节存在挂起录音 invocation 时，新的不同 invocation 返回 HTTP 409 `invocation_suspended`。 |
| `/api/v1/sdui/deployments/{deploymentId}/export` | `GET`；需账号 JWT。部署详情按当前部署 ID 从冻结执行计划导出本机触发器与参数模板，不包含完整编辑器业务定义，不依赖已安装应用列表；离线或尚未确认安装时也可导出，设备动作仍须完成安装后执行。模板凭据留空，随后调用凭据导出接口填入新密钥。部署不存在返回 `40400`；已停止、执行计划缺失或无外部触发器返回 `40900`。 |
| `/api/v1/sdui/deployments/{deploymentId}/credential/export` | `POST`；需账号 JWT。为活动部署签发新 `EXTERNAL` 密钥，在同一事务中撤销该部署旧的 `EXTERNAL` 密钥；仅此接口响应含新明文密钥。详情页将其填入当前部署的集成模板。设备 `TRIGGER` / `REPORT` token 不受影响；停用部署或无外部触发器时拒绝。 |
| `/api/v1/sdui/mcp/businesses/{businessId}` | MCP Streamable HTTP 无状态端点（协议 `2025-11-25`），提供 `initialize`、`tools/list`、`tools/call`、`ping`。客户端用 `X-Space-Id` 指定租户、用 `X-AgentNexus-Credential` 传部署 EXTERNAL 密钥；详情页在轮换密钥后可下载 MCP 客户端配置与 Skill Markdown。 |
| `/api/v1/sdui/editor` | 编辑器业务资源读取；未保存草稿由前端维护，定义只通过带 `expectedVersion` 的业务定义 `PUT` 保存。 |
| `/api/v1/sdui/businesses`、`/api/v1/sdui/deployments` | 业务定义保存与版本、冻结、预检、安装、卸载/逐设备 reset、状态与凭证导出，以及外部业务触发。 |
| `/api/v1/sdui/runs`、`/api/v1/sdui/devices/{id}/runs` | 业务交互执行记录与幂等查询；AI 外部触发响应若为 `running`，使用 `GET /runs/{runId}` 取终态，并携带与发起时相同的 `X-Space-Id`。 |
| `/api/v1/sdui/debug` | v2 request/view、设备请求/事件 SSE 与按设备传输诊断（待处理请求、队列、拒绝信封、丢弃帧）。 |
| `/api/v1/sdui/artifacts` | 业务运行产物及二进制下载。 |
| `/api/v1/agent`、`/api/v1/chat-client` | Agent 与对话流。 |
| `/api/v1/mcp` | MCP 连接管理。 |
| `/api/ai/conversations` | 会话与消息。 |
| `/api/v1/drawthings/image` | 本地 DrawThings 图像生成。 |

## 终端运行状态

终端详情统一读取 `GET /api/v1/sdui/devices/{deviceId}/runtime-status`，返回：

- `deviceId`、`online`、`observedAt`：设备、连接状态与带时区的查询时间。
- `businesses`：按已保存运行顺序排列的部署，第一项为主业务。每项包含 `deploymentId`、`businessId`、`businessName`、`deploymentSerial`。业务数量取列表长度。
- `configuration.confirmation`：`confirmed`（终端已接受配置）、`unconfirmed`（尚未确认）、`none`（无配置）、`unknown`（部署存在但配置状态不可用）。离线时保留已有确认记录；确认不代表业务动作已执行。
- `view`：平台保存的最近视图记录，包含 `kind`（`section/image/canvas/none/unknown`）、`sceneId`、`deploymentId`、`sectionType`、`snapshotAvailable`。通过场景确定视图归属，不用最近一次流程归属代替。没有传输会话不代表没有视图。当前 Section 快照可按需从调试视图接口读取。

`PUT /api/v1/sdui/devices/{deviceId}/runtime-status/business-order` 接收 `{ "deploymentIds": [...] }`，必须包含该设备所有已部署业务且各出现一次，第一项为主业务。应用成功后返回同一份运行状态结构；设备离线或应用失败返回业务错误。前端调整顺序仅产生待应用列表，成功后才更新已保存的主业务。

调试接口 `/debug/{deviceId}/view/state`、`/debug/{deviceId}/business/config-status` 保留详细快照、整机规则组与绑定统计，供调试用途。产品面板不展示场景数、绑定数、单部署配置版本或传输计数。

## 使用与维护

- 配置期使用设备无关的静态动作目录；设备能力匹配在部署时进行。
- 定义保存和部署冻结都必须携带当前 `expectedVersion`，避免并发编辑时保存或冻结了用户未校验的版本。
- 新增、删除或改名 Controller 路由时，更新本表并核验 Swagger。
- 不再维护已移除的数据源、文件和文档管理 API 的静态说明。
