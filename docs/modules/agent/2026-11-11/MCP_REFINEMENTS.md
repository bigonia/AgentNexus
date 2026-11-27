# 真机反馈后的 MCP 优化

本轮实现基于 [首次接入真机测试](MCP_LIVE_TEST.md) 的实际问题。四个顶层入口保持不变，完整授权下可发现 98 个操作。只读/变更入口及当前权限校验保持一致。

## 音量可直接发现及设置

新增 `set_volume`，归入 devices 分组，名称可命中英文 volume，描述可命中中文“音量”。无需创建工作流。仅执行授权开放发现与调用，设备控制仍校验账号归属；未支持相应动作时返回真实失败。

```json
{"name":"nexus_discover","arguments":{"name":"set_volume"}}
```

读取契约后按以下方式设置；保留原 requestId，按 operationId 或原 requestId 查询 get_operation 到 finished=true，并核对成功状态后再播放音频：

```json
{"name":"nexus_execute","arguments":{"operation":"set_volume","arguments":{"deviceId":"自己的设备ID","requestId":"volume-five-001","value":5}}}
```

value 为 0～100 整数，0 为静音。设置不播放声音、不接管前台、不自动恢复旧值，使用现有设备音量控制与后台操作记录。结果区分 requestedValue 和 readbackSupported=false，确认点为终端设置回执。

当前固件仅支持 system.volume.set，没有音量读取协议。本轮没有伪造 get_volume 或将期望值当实时音量；真正读回需要后续终端协议与固件升级。get_notification_options 现在返回 volumeControl（设备支持情况、setOperation、readbackSupported 和使用限制），消除文案与实际输出不一致。设备支持不等于当前 Token 已授权，调用仍应先 discover(name)。

## 列表摘要与按需详情

| 操作 | 默认结果 | 获取完整详情 |
| --- | --- | --- |
| page_deployments(deviceId,offset?) | deployments/total/nextOffset/online；每页8项，仅含部署标识、目标资源、状态、简短错误和时间，不包含 observation/lastCommand | 同操作传 deploymentId，不与 offset 混用 |
| workflow_apps_list(deviceId,offset?) | apps/total/nextOffset；每页8项，保留安装/启用/忙碌/恢复错误、默认入口、排序及两类修订，移除完整 definition 和 recentEvents | workflow_status(workflowId) 查看完整冻结部署；workflow_list_events 看事件 |

应用摘要保留 deployment.revision（配置排序用）及 workflowRevision（冻结工作流修订），防止上下文压缩导致错误修订写入。此变更只作用于 Agent MCP/相应业务操作服务，底层运行状态和前端设备管理查询不改。旧调用方需要改用 apps 字段，不保留旧的列表 result 形态。

渐进披露同时作用于工具发现与运行结果。此处只报告结构收敛，没有把样例尺寸或单元测试当真实任务 token 降幅。

## 场景与完成引导

- business 指南增加可直接 review/save 的最小单设备 BusinessDefinition：初始化显示 text_section，无音频。示例要求先核对真实设备模板，并明确 expectedRevision、设备绑定和部署步骤。
- Studio 删除成功后明确记录已删除，不再指向 studio_get_deployment 查询不存在的资源。
- 卸载返回后指导核对逐设备清理结果，全部确认才删除记录；不会把部分清理说成全部卸载。
- 运行列表返回后指导按 runId 查询 studio_get_run，而不是再次泛化引导查询部署。
- 前端导出的 Agent 接入包同步音量使用、列表结果和详情查询说明。
- 接入检查脚本现在要求显式 --url 与 --token-file，不再悄悄使用历史环境地址和失效凭据。

## 验证与上线边界

后端使用根目录临时验证 POM，将 build.directory 指向 /tmp/agentnexus-mcp-verification，运行以下4类相关用例，避免改写正在运行服务的 target/classes、触发 DevTools 重载：

- AgentMcpRefinementTest：音量控制不触发播放、范围校验、授权发现及执行、应用摘要分页和修订保留。
- AgentMcpGatewayTest：渐进发现、权限及 Studio 删除引导。
- AgentPageToolServiceTest：列表诊断裁剪及按ID完整详情、Unicode源码读取等。
- AgentSceneControllerTest：实际传输层及参数错误契约定位。

共22个相关用例通过，后端已编译。前端通过 corepack pnpm build（TypeScript检查及生产构建）；没有新增或运行前端测试。脚本以 AST 解析检查语法，未使用凭据访问线上。

本轮没有更新运行服务、没有真机命令、重启或音频播放。此前的真实联调结论与本轮代码验证分开；新增 set_volume 和新列表返回形态仍需上线后按相同首次接入流程复测。临时验证 POM在完成后移除。
