# Agent 资源准备与部署接入

> 当前接入方式（2026-11-24）：本文保留下方首期设计记录。独立 authoring、deployment MCP 已移除；统一使用 `POST /api/v1/sdui/mcp/agent` 和用户 Bearer Token，通过 `nexus_discover` 查询已授权操作，再调用 `nexus_read` / `nexus_execute`。当前凭证默认启用业务编辑与自动化执行权限，接入包只导出一个 MCP 服务；无需重新签发 Token 来访问旧 MCP 地址。详见 [当前 MCP 能力](../2026-10-30/MCP_CAPABILITIES.md)和[凭证说明](../MCP_CREDENTIALS.md)。下方旧工具名与示例不得直接作为当前 MCP 调用契约，应以发现结果为准。

更新（2026-10-29）：部署已简化为直接调用 `deploy_business`，无需先检查、手动同步或刷新素材清单。配置、设备归属和编译检查仍由平台执行；快照创建后，安装流程自动刷新必要的素材清单并同步缺失素材。离线设备保留等待上线的部署，重连时同样自动准备素材。每台设备的素材准备等待上限为 45 秒，超时或同步失败在逐设备结果中返回，可使用 `retry_deployment_install` 重试已有部署。素材内容身份仍绑定部署版本，不会用更新后的素材替换。下文原有显式资源准备流程可作为诊断工具使用，不再是部署前置操作。

人工编辑器点击部署会自动保存未保存的草稿，无需退出弹窗另行保存、校验。配置错误仍会阻止部署；失败设备可在部署弹窗直接重试。


日期：2026-10-16。状态：第二阶段已实现。资源准备与业务编辑分开授权，复用平台编译、固定素材检查、同步、对账、冻结、安装和运行查询服务。临时素材消费与编辑器内助手现已接入，见 [第三阶段说明](MATERIALS_AND_EDITOR_ASSISTANT.md)。

## 授权与地址

在“Agent 接入”勾选“新 Token 允许同步素材、部署、触发及回收当前账号业务（含外部凭据导出）”，生成 Token 并导出。接入包新增 `agentnexus_deployment` MCP 服务、`deploymentBaseUrl` 和 `DEPLOYMENT.md`。

部署授权与业务编辑授权独立：可以只允许 Agent 部署已有业务，不允许修改定义；只授予编辑权限也不能发起素材同步或部署。现有 Token 默认没有部署权限，登录 JWT 可以访问两套入口。账号由认证身份确定，不能用 `X-Space-Id` 切换。

- MCP：统一使用 `POST /api/v1/sdui/mcp/agent`；原独立部署入口已移除。
- HTTP 契约：`GET /api/v1/sdui/agent-deployment/tools`。
- HTTP 操作：`POST /api/v1/sdui/agent-deployment/{工具名}`。

请求使用 `Authorization: Bearer <凭据>`。HTTP/MCP 共用执行逻辑及结构化错误。

新增迁移 `V24__agent_deployment_access.sql`：Token 增加默认 false 的 `deployment` 列，新增账号内唯一的部署请求表。请求记录与冻结快照在同一事务提交，安装发生在提交之后。正常启动由 Flyway 执行，未修改现有生产数据库。

## 工具与操作流程

| 工具 | 参数 | 结果与边界 |
| --- | --- | --- |
| `list_devices` | 空对象 | 当前账号可绑定设备 |
| `inspect_business_deployment` | `businessId`、`expectedRevision`、`localDeviceId`、可选 `targetDeviceIds` | 编译已保存修订，检查绑定、配置、额度与固定素材依赖；不创建部署或签发凭据 |
| `get_device_resources` | `deviceId` | 当前观察清单、是否可信、在线状态 |
| `refresh_device_resources` | `deviceId` | 显式全量对账，最长等待 30 秒；超时需继续查询 |
| `sync_material` | `deviceId`、`resourceId` | 提交同步任务，不代表资源已就绪 |
| `get_sync_job` | `deviceId`、`jobId` | 同步进度、状态与错误 |
| `retry_sync_job` | 同上 | 重试可重试的失败传输 |
| `cancel_sync_job` | 同上 | 请求取消，之后查询清理结果，不删除完整文件 |
| `deploy_business` | 检查工具参数，加必填 `requestId` | 重新冻结、检查素材并安装，返回部署 ID 与逐设备结果 |
| `get_deployment_request` | `requestId` | 找回已提交部署，处理响应丢失 |
| `get_deployment` | `deploymentId` | 冻结部署与逐设备当前状态 |
| `retry_deployment_install` | `deploymentId` | 重试已有快照的安装，重新预检并检查当前设备归属 |
| `get_deployment_runs` | `deploymentId`、可选 `page`、`size` | 执行记录和步骤失败，默认 page=0、size=20，size 最大 100 |

推荐流程：

1. 选择设备，提交已保存业务的具体修订和绑定进行检查。
2. 根据 `dependencies` 中的设备、素材及原因，显式提交缺失素材的同步任务；能力不支持等问题不能靠同步修复。
3. 查询任务确认完成，再刷新设备清单并重新检查。
4. 使用稳定 `requestId` 部署同一修订和绑定。
5. 查询逐设备状态；安装部分失败时重试已有部署，不重新冻结。通过运行记录判断初始化或后续交互执行结果。

准备检查与正式冻结共用编译和额度逻辑，素材依赖与安装检查共用实际消费设备路由，包括本机向对端执行和镜像对端向锚点执行。依赖返回 `deviceId`、`flowKey`、从零开始的 `stepIndex`、`parameter`、`resourceId`、内容 hash、`ready` 和 `reason`，可定位到需要准备的位置。

检查结果 `advisoryOnly=true`，没有永久有效的“可部署许可”。设备离线、缺素材或清单失效会使 `ready=false`；正式冻结与安装重新检查当时状态。不传输、不在线回退，也不更改业务定义。对不含固定素材的离线设备，既有部署机制仍可记录等待上线，不保证立即安装。

## 幂等、失败与恢复

部署示例：

```json
{
  "requestId": "替换为本次部署意图的随机ID",
  "businessId": "biz_example",
  "expectedRevision": 3,
  "localDeviceId": "device_local",
  "targetDeviceIds": ["device_target"]
}
```

同一账号内，`requestId` 绑定业务、修订和规范化设备绑定。相同参数重复提交只返回已有部署，不再次创建快照或自动安装；改变参数会返回 `request_conflict`。不同账号可独立使用相同请求 ID。不同部署意图必须使用新的 ID。

冻结失败不会留下请求记录或部署快照，可以修复后用原 ID 重试。并发数据库状态变化返回 `concurrent_change`，继续查询或重试原 ID；并发事务最多提交一个对应快照。

首次冻结提交后开始安装。若进程退出、连接出错或响应丢失，可以用 `get_deployment_request` 找回部署。安装异常返回 `installation_result_unknown`，`detail` 保留请求和部署 ID；查询状态后使用 `retry_deployment_install` 继续。请求查询暂时不存在可能是原调用尚未提交，不能据此换一个 ID 重新部署。

批量安装允许部分成功。操作成功响应表示取得安装结果，不代表全部设备生效；分别查看 `installation.failed/offline/devices` 与 `status.deviceStatuses`。素材播放完成、显示确认与真实物理效果仍需分别验证。

准备/部署拒绝保留平台稳定错误码，如 `edit_conflict`、`config_invalid`、`device_not_owned`、`compile_failed`；HTTP 通常为 422，修订或请求冲突为 409。未知或他人设备/部署为 404；对账超时为 504。MCP 失败为 `isError=true`，结构化原因和恢复身份放在 `structuredContent`。部署响应不导出 EXTERNAL 明文凭据，可以显式调用 `export_deployment_credential` 导出并轮换凭据，旧凭据立即失效；不要记录明文或每次触发重新导出。

## 验证与限制

后端专项验证命令：

```sh
./mvnw -q -Dtest=AgentDeploymentServiceTest,AgentAuthoringAuthorizationTest,BusinessAuthoringServiceTest,BusinessAuthoringControllerTest,BusinessMaterialServiceTest,MirrorDeploymentTest,DeploymentPreparationTest test
bash scripts/agent-deployment-db-test.sh
```

数据库脚本使用本机 `initdb`、`pg_ctl` 和 Python，创建独立临时 PostgreSQL 集群和随机端口，结束时停止。不会读取应用数据库配置或凭据。测试使用真实请求表迁移、事务与并发锁，冻结快照写入由模拟服务代替；验证账号隔离、重复请求恢复、失败回滚和并发最多提交一个快照，不能替代完整 JPA 部署集成测试。临时数据与日志保留在系统临时目录。

前端目录执行：

```sh
node --test scripts/agent-authoring.test.mjs
npm run typecheck
npm run build:test
```

本次后端专项 34 项、独立 PostgreSQL 数据库测试 4 项、前端授权与导出回归 4 项通过，前端类型检查与构建通过。

尚未对真实设备执行同步、显示、播放、换卡或重连验收，也未启动完整平台验证全部迁移和 JPA 部署链路。

## 第三方 Agent 反馈优化（2026-10-16）

部署授权现在涵盖实例查询、外部凭据轮换导出、业务触发和回收。已有 deployment Token 同样获得这些能力；不具备部署授权的 Token 不能访问。

| 工具 | 参数 | 结果与边界 |
| --- | --- | --- |
| `list_deployed_businesses` | 空对象 | 成功安装的业务及设备列表 |
| `get_business_instance` | `businessId`、`deviceId` | 冻结实例、在线状态、触发器及 values 名称/类型 |
| `export_deployment_credential` | `deploymentId` | 轮换并返回 EXTERNAL 凭据；旧凭据失效 |
| `trigger_business` | `businessId`、`triggerName`、`credential`、`idempotencyKey`、`values` | 复用平台校验与去重，拒绝及运行失败返回工具错误 |
| `get_run` | `runId` | 查询受理后的运行状态和步骤结果 |
| `list_deployments` | 可选 `page`、`size` | 包括已停止部署的分页记录 |
| `uninstall_deployment` | `deploymentId` | 卸载，逐设备结果需确认；离线清理不能宣称成功 |
| `delete_deployment` | `deploymentId` | 先卸载，全部设备确认后删除；失败保留记录 |

推荐闭环：部署并确认安装 → 查询实例入口 → 显式导出一次凭据 → 按契约提供 values 与稳定 idempotencyKey → 查询 runId。相同调用重试保留幂等键，新的业务调用使用新键。回收顺序为卸载、删除部署记录、authoring `delete_business` 删除定义；存在部署记录时不能删除定义。

MCP 静态工具和动态业务工具均声明 annotations 与 outputSchema。authoring/deployment 的输出声明 `ok/result/error/reason` 信封；设备端和动态业务端声明开放对象以及公共字段，尚未逐工具细化所有嵌套结果。设备端文本 content 改为实际 JSON，同时保留 structuredContent 和 Canvas 图片；纯文本客户端也能读到 sessionId、设备列表与操作详情。文本与结构化输出重复是互操作性的明确取舍；大型 authoring 契约继续使用 deviceId/action 缩小范围。

本次未开放素材上传/删除、冻结中的按钮问答与按键收件箱、真机截图、事件订阅、固件/网络运维或回滚。会话仍需 connect_agent 显式取得，重启后重建，不隐式接管其他会话。未执行真机验收或完整 JPA 部署集成验收。
