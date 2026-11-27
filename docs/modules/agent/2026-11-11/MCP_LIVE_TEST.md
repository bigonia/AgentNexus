# MCP 首次接入真机联调记录（2026-11-11）

已完成首次接入核心链路真机验证：通知、自定义页面开发部署及恢复、工作流实体按键、Studio 安装初始化与清理。结论仅覆盖下列场景，不代表全部 97 个操作或所有故障场景验收通过。用户已明确允许重启并恢复原模块，并确认首轮画面和提示音正常。

## 测试方法与边界

使用用户提供的线上 HTTPS MCP 入口，官方 Python MCP SDK 1.26.0（启用输出契约校验），完成 initialize → tools/list → guide → discover → read/execute。目标设备为账号唯一在线设备 sd1。未通过数据库或内部 HTTP 调试接口控制设备；开发和操作参数取自本轮 MCP 返回的指南、契约和实例查询。

本执行者已有项目背景，因此这是“限制操作信息来源的首次接入模拟”，不是独立、零背景模型盲测。没有测量独立模型任务成功率或完整 token 消耗。仅在发现真实协议错误后读取实现以修复，修复后的步骤不作为未经干预的首次接入成绩。

Token 仅放在权限为 600 的临时文件，报告及代码不包含凭据。

## 已完成的验证

| 场景 | 实际结果与证据 | 判断 |
| --- | --- | --- |
| 初始化和授权发现 | 协议 2025-11-25；顶层仅 nexus_guide/nexus_discover/nexus_read/nexus_execute；11 分组、97 操作；list_devices 发现在线 sd1 | 通过 |
| 单操作契约 | discover(name) 返回 inputSchema、callVia、invocationTemplate；按契约读取设备状态 | 通过 |
| 只读入口保护 | 用 nexus_read 调用 show_content 返回 invalid_arguments、正确入口提示与 contractLookup | 通过 |
| 音量设置 | 经 workflow 动作 device.volume(value=5)，review → save(revision=1) → run → get_run；运行 cd9bf848-3eec-4603-a2c4-b4edec6b5e05 的 volume 步骤 succeeded/terminal_ack | 通过终端确认；无独立音量读回 |
| 通知与轻提示音 | 设置音量 5 后才发送 notify(tone=low,display,durationSeconds=3)；operation 901a0af0-851a-4c61-9566-031371164914 成功；display=terminal_acknowledged，audio=audio_received | 协议及用户现场画面/听感确认通过；API 回执本身不代表播放完成 |
| 幂等重试 | 完全相同 requestId/参数重试 notify，返回同一 operationId 和原成功结果 | 通过；未请求第二次播放 |
| 页面渐进发现 | page_list 返回 8/14 摘要与 nextOffset=8；按 custom.environment 查询单页后才返回 temperature/summary 字段 | 通过 |
| 已部署 Lua 页面展示 | 使用实际字段 temperature=25.5、summary，show_content(type=ui,durationSeconds=5)；operation 0326e514-8dfb-4469-8f98-1b66c86542ef 获得终端 ACK | 协议及用户现场画面确认通过 |
| Lua 源码编辑前读取 | 活跃模块分 4 次、每次最多 1000 Unicode 码点读取，共 3741 字符；依 nextOffset 拼接完整源码 | 通过 |
| 原源码保存去重 | 完整源码原样 page_create_module 返回原资源 102044e2-3e7b-4cb7-b66b-cb5ffdd660de、相同 SHA256；未替换模块 | 通过 |
| 工作流开发与安装 | 测试菜单 review 无问题 → save revision=1 → enable；已有默认应用时新应用为 standby，未谎报入口激活 | 通过 |
| 打开工作流入口 | workflow_open 后 installationState=ready、activeRevision=1、triggerPageActive=true | 通过终端确认 |
| 输入边界 | device_get_inputs 返回按键、系统保留/菜单用途及 simulation.available=false；没有伪造真实按键 | 通过；后续真实菜单按键闭环见下文 |
| Studio 独立体系 | 按 schema/action/template 构造 BusinessDefinition；review 零错误 → save revision=1 → inspect 绑定真机 ready=true、无依赖；随后删除测试定义成功 | 开发及预检通过；后续正式安装初始化与清理见下文 |
| 部署精确查询 | page_deployments(deploymentId) 首次触发 SDK 输出契约错误；修复后同一活跃记录可由 SDK 正常读取且无顶层 error:null | 原失败，修复后复测通过 |

## 实际发现与处理

### 1. 输出契约错误（已修复并复测）

成功的 Lua Deployment 实体包含顶层 error:null，但四个网关入口的 outputSchema 将 error 声明为 string。官方 SDK 抛出 Invalid structured content returned by tool nexus_read，客户端无法使用返回结果。普通 HTTP 或只检查 ok=true 的脚本会漏掉该问题。

修复 AgentToolTransport.normalize：对可选信封字符串 error/reason，值为 null 时省略字段；保留真正错误文本和业务内部嵌套结构。扩展既有精确部署查询回归断言。17 个相关用例通过。线上入口恢复后，重新查询活跃部署并经 SDK 校验成功。

注意：编译触发了本机已运行开发服务的 DevTools 热重载，线上入口曾短暂 502。服务自动恢复，持久应用保留，默认应用恢复，测试应用成为 standby；重新 workflow_open 后恢复测试菜单。这是一次观察到的恢复行为，不能替代计划性的故障注入验收。设备没有因此重启。

### 2. 音量功能难以发现（待优化）

query=volume 无匹配；query=音量 返回 get_notification_options/notify，但 options 实际未提供音量设置或当前音量。需要继续读取工作流 actions 目录才能找到 device.volume，再创建并运行专门工作流。通知选项的描述“及音量选项”与实际返回不一致。

建议提供直接、可发现的设备音量设置与真实状态读回，并在通知指南中明确音量是设备全局状态。安全场景下，缺乏音量读回是实质能力缺口；不能以已调用设置替代独立测量。

### 3. 渐进披露尚未覆盖运行结果（待优化）

page_deployments 列表虽然最多 8 项，但每项包含 observation 中的完整存储状态、页面字段和历史命令。现有 6 条记录已造成大段重复上下文。workflow_apps_list 也嵌入冻结完整 definition、operations 等。

建议列表只给状态、修订、目标、简短错误和详情定位；单 deploymentId/workflowId 查询再展开诊断，必要时使用 section 选择状态/定义/事件。渐进发现工具目录只是第一步，执行结果同样需要预算。

### 4. 指南的有效部分与限制

工作流“安装不等于激活”、原 requestId 重试、两套业务 JSON 不混用、Lua 整包替换与单独确认重启、输入模拟未实现等指导与实测一致。Studio 没有完整场景示例，本轮仍可由 schema/action/template 组合出可校验定义，但轮次多于工作流，应补最小单设备展示示例。

## 用户配合后的闭环验证

### 实体按键

用户短按确认后，workflow_list_events 返回真实终端事件 19c452cd-d04d-4357-9710-b7929d4ad590，state=accepted；关联运行 a3f3e441-e9f1-464b-b765-290003e53acc 的 entrypoint.source=terminal、value=ok，display.text 步骤 succeeded/terminal_ack。没有调用输入模拟或直接运行工作流冒充按键。

### 新 Lua 页发布与恢复（共两次设备重启）

1. 保留原模块的完整七页声明和绘图函数，仅追加 custom.mcp_live(message)；通过 page_create_module 创建资源 3ccb78a1-d00b-4fbc-a930-d31d862354d1，SHA256=748bc65098fcb7b9e86f7a37784937cc38cd175d6a5ef516877045c73c4afdd3。
2. page_deploy 创建部署 bdeade02-6ba7-4afb-aec1-e3297c4bf484；依序观察 preparing/selecting/awaiting_restart，再基于用户明确许可 page_restart(confirm=true)。没有把配置受理误报为加载成功。
3. 重启期间查询返回 verifying/not_connected，继续查询原 deploymentId；重新上线后 active，新增页 ready/available=true，字段与声明一致。
4. 重启后重新执行 device.volume(value=5)，运行 3832a359-fa1a-49bd-b386-40a7db3efceb succeeded；之后没有音频测试。show_content 展示新页，operation 2ba8dc9d-f427-4b9c-921c-f7505b7ff8a0 succeeded/terminal_acknowledged。新增页没有单独取得用户视觉确认，展示结论限于终端 ACK。
5. page_rollback 创建恢复部署 fc274f32-af60-44b7-93f9-2c7225eda264，目标为原资源/原哈希；等待 awaiting_restart 后再次显式重启，最终 active。
6. 恢复后模块 SHA256=d159228a20c139b44c22cd5d49487f46d776f744ad4c6d44a9202cd0768e17e1，页面契约哈希回到 805710043957025cc12b9f2013b11cef0a97a9d7bb26aef548a41d7a3b6ec01e；分页核对全部 14 个页面，原七个自定义页面全部 available，新增测试页不再存在。
7. 第二次重启后重新执行音量 5，运行 0c622367-a360-4c39-921b-fcf9263b4774 succeeded。未独立读回物理音量，也未恢复为较高音量。

### Studio 正式安装与清理

根据首次接入时已发现的 BusinessDefinition 契约，重新创建独立 Studio 测试业务（初始化 ui.show，文本页，无音频）。review → save(revision=1) → inspect(ready=true) → deploy：

- 部署 d5ab7c95-ff66-4b34-813b-ac11cb672bde，逐设备 succeeded=1、failed=0，状态 active。
- 安装维护记录通过；初始化运行 b71fb194-607d-4a54-b7e5-1d96464f964a 为 passed/terminal=true，ui.show 步骤 status=ok。
- studio_get_run 通过官方 SDK 输出校验，返回正确 Studio 运行与步骤；不会指向 workflow_get_run。
- studio_uninstall_deployment 逐设备确认 uninstalled；随后删除部署记录及测试业务均返回 deleted=true。

另发现一项指导瑕疵：studio_delete_deployment 成功后，网关仍按 deploymentId 泛化添加“查询该部署”的 nextAction，而记录已经删除。没有阻断清理，但建议按操作结果定制后续引导，避免成功后引导查询不存在的资源。

## 最终现场状态与范围

- 测试菜单已卸载，terminalCleanupConfirmed=true；原音乐播放器已重新 workflow_open，ready、activeRevision=4、triggerPageActive=true，原默认入口及 deployment.revision=6 保持不变。打开入口没有播放歌曲。
- 原 Lua 模块恢复，测试页已移除；Studio 测试部署和业务已清理。新 Lua 测试资源、工作流测试定义及历史记录保留作审计，不再激活。
- 音频只在最初设置音量 5 并获得终端确认后测试轻提示音；用户确认正常。两次重启后均重设音量 5 并得到成功回执，没有再播放音频。
- 未测范围包括全部处理器/外部授权/录音/素材播放组合、多设备、故障模块、断电、超时重试等；没有以核心链路通过代替这些场景的验收。
- 下一步优化优先级：直接音量操作与状态读回；部署/应用列表摘要化；Studio 最小场景示例及按操作精确生成 nextAction。

## 验证命令

```sh
uv run scripts/sdui-agent-mcp-check.py --url <用户提供的HTTPS入口> --token-file <本地凭据文件>
./mvnw test -Dtest=AgentMcpGatewayTest,AgentPageToolServiceTest,AgentSceneControllerTest -q
```

最初接入脚本中的旧地址不可达、旧 Token 在本机返回 401；提供当前入口和凭据后成功。后续应让首次接入包携带当前环境地址，且检查脚本明确要求地址/凭据，避免陈旧默认值误导。
