# 外部调用与部署安装状态修复

日期：2026-11-25。状态：代码和部署模板已修改，专项自动检查通过；未重启服务、未应用 VPS 配置、未做真机或公网联调。

## Studio 部署状态与重试

`status=active` 继续表示部署记录有效，不表示设备安装成功。部署查询新增 `installationState`（pending、installing、installed、partial、failed、stopped）、`ready` 和 `nextAction`。只有有效部署的全部目标设备安装状态为 ok，才返回 ready=true；离线与具体错误继续看逐设备状态。

MCP 部署结果同步返回 ready 和 nextAction。前端部署列表及详情展示安装状态，不再以“有效”代替安装结果。失败或结果不明时先查询已有 deploymentId，再调用 `retry_deployment_install(deploymentId)`；不通过新 requestId 重复创建冻结部署。外部凭据绑定具体部署，重试同一部署不需要重新导出；主动导出会轮换凭据。

## V2 external 应用

`workflow_run` 仍可直接运行保存的 external 定义。需要对外导出 HTTP 操作时，先用 `workflow_enable` 持久保存并启用应用冻结修订，再调用 `workflow_external_grant`。

external 启用不打开页面、不安装前台规则，不参与默认页面恢复，也不能设为首页；停用、卸载、凭据到期／撤销及修订变化仍会阻止外部调用。此路径要求至少绑定一台有效归属的设备，绑定列表中的第一台用于应用管理记录，执行前仍校验全部绑定设备。

## Studio HTTP 凭据认证

仅 `POST /api/v1/sdui/businesses/{businessId}/triggers/{triggerName}` 免平台 JWT，控制器校验请求体中的 EXTERNAL 凭据。凭据有效后依据设备归属建立用户上下文，并检查用户启用状态，再进入部署、业务匹配、设备安装和触发器校验。其他方法与管理接口继续要求平台身份。

请求示例（占位符）：

```json
{
  "credential": "<当前部署导出的凭据>",
  "idempotencyKey": "<本次调用的稳定标识>",
  "values": {}
}
```

外部调用无需附加管理员 JWT 或 Agent Token。安装未确认时返回 409 instance_not_applied，而不是绕过安装校验执行。

## 公网配置

`ops/nginx/sdui-agent-only-locations.conf` 新增 Studio 触发和 V2 操作调用／运行查询的精确路径范围，只允许 POST；不开放管理列表或定义读写。MCP 模板只保留统一 agent 入口。

线上生效仍需发布后端和前端，并将模板按实际 VPS include 结构应用、检查 Nginx 配置后 reload。仓库模板修改不能证明线上代理已经开放。

## 验证

- `./mvnw -Dtest=ExternalTriggerAccessTest,WorkflowExternalEnableTest test`：4 项通过。覆盖无效外部凭据、按设备用户建立上下文、未安装拒绝、管理路径仍受保护，以及 external 启用不打开前台页面。均为模拟依赖检查，不是真实设备验收。
- 前端 `corepack pnpm build`：TypeScript 检查与生产构建通过；环境无独立 pnpm 命令，使用 Corepack 调用。

本文记录的外部调用修复与整体调度重构分别验证。后续已完成[设备操作、排队与临时页面重构](DEVICE_OPERATION_REFACTOR.md)的代码及本地专项验证，移除原交互占用门禁；两部分均仍需发布和真机验收。
