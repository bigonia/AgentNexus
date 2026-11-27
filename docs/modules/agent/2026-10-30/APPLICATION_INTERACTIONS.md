# 应用输入与外部交互

终端应用有两种入口：用户在当前页面按按钮或确认菜单，以及外部系统调用应用明确开放的操作。两种入口复用具名操作，运行结果统一查询。普通按钮事件执行预定义逻辑，不会自动唤醒外部 AI。

## 已实现的平台能力

应用定义可声明 `operations`，每个具名操作有说明、`inputSchema` 和动作序列 `actions`。主动作使用 `{id,type:"invoke",operation,with}` 调用操作；操作只访问自己的输入和步骤结果，不读取调用方事件或其他操作的输出。操作内部不允许再次 invoke，无递归、循环或脚本。最多16个操作，整个定义最多64个步骤。

菜单确认通过 event.value 取得选择值，再作为输入传给操作。菜单焦点移动仍由终端原生处理。device_event 应用还可通过 buttonBindings 绑定当前触发页面内的其他按钮，每项为 `{event,operation,with}`，最多8项。平台拒绝重复事件、系统导航键，以及在菜单应用上覆盖原生按钮；附加绑定随应用规则统一下发，不需要新增固件协议。

`exports` 明确列出允许外部调用的操作。Agent 使用 workflow_get_operations 查询安装快照中的操作和输入要求，workflow_invoke 传入 workflowId、expectedRevision、operation、requestId 和 input。使用冻结部署修订；修改草稿不会改变正在使用的接口。外部调用不自动打开应用，显示动作要求应用已在前台；其他应用或 Agent 持有的资源不会被抢占。

外部动作建议使用明确的 play、stop；终端确认可使用 toggle。接口重试必须保留相同 requestId、操作和输入；参数不同返回 request_conflict。离线拒绝新执行，不缓存到上线后补执行；已有请求可在凭据仍有效且部署仍启用时找回原运行。

## 外部系统接入

Agent 使用 workflow_external_grant 为指定安装修订和导出操作签发限时凭据，有效期1至365天。凭据仅签发时返回，数据库只保存摘要；workflow_external_list 返回元数据，workflow_external_revoke 撤销后续访问。不向外部系统分发管理用 MCP Token。

发起调用：

```text
POST /api/v1/sdui/apps/{workflowId}/operations/{operation}/invoke
Content-Type: application/json

{
  "credential": "签发时取得的受限凭据",
  "expectedRevision": 4,
  "requestId": "调用方唯一请求标识",
  "input": {"songId": "音频素材ID"}
}
```

接口返回202及运行记录；受理不等于动作成功。继续查询：

```text
POST /api/v1/sdui/apps/{workflowId}/runs/{runId}/query
Content-Type: application/json

{"credential":"同一受限凭据"}
```

运行记录的 entrypoint 包含 source 和 operation，steps 包含操作内步骤及确认结果。查询只能读取该凭据授权操作的运行。升级到其他部署修订后旧凭据失效，需要重新签发；停用、卸载、设备解绑、用户停用及凭据过期均阻止新访问。重启不重放未完成动作。

## 输入发现与按键模拟

Agent 使用 device_get_inputs 查询设备按钮声明、系统保留用途、菜单原生功能、当前应用和页面标识，以及模拟支持状态。绑定前读取当前设备能力，不硬编码键位。

按钮显示名称统一为 **A/B/C**，协议事件保持终端原始标识：

| 显示名称 | 终端原始标识 | 短按事件 | 默认用途说明 |
| --- | --- | --- | --- |
| A | `plus` | `button.plus.short_press` | 切换选择 |
| B | `pwr` | `button.pwr.short_press` | 确认 |
| C | `boot` | `button.boot.short_press` | 返回／取消 |

MCP `device_get_inputs` 的按钮项提供 `name`、`label` 和原始 `event`；返回的 `buttonPresentation` 解释显示名称映射。`workflow_get_contract` 的 overview/example、Studio authoring 的 overview/triggers 及编辑助手契约均提供该映射。绑定使用实际返回的 `event`，不要写 `button.A.*` 等显示名称。其他手势仍使用终端声明的 `down/up/short_press/long_press`。

默认用途只是界面说明，不保证终端实现或允许绑定；C 键可能被固件保留、没有声明短按，必须检查当前设备的 `configurable`、`systemReserved`、`nativeMenuAction`。菜单页的 A/B 原生操作也不能被自定义绑定覆盖。历史调试记录中的 `plus/pwr/boot` 是原始日志，并非另一套按钮名称。


**需要终端配合：按键模拟尚不可执行。** device_simulate_input 已提供参数校验和明确错误入口，参数包含 deviceId、expectedAppId、可选 expectedSceneId、event 和 requestId。平台先校验归属、在线、前台应用、页面和按钮短按，再返回 terminal_support_required；不会发送未约定命令，也不会绕过终端直接触发工作流。

终端后续需要补充以下能力，完成前 simulation.available 始终为 false：

1. 声明支持输入注入的请求能力及可模拟按钮集合；第一阶段仅短按，不包含复位、刷机、长按或组合键。
2. 注入走真实按钮事件分发路径，包括当前菜单焦点移动、菜单确认和页面规则；校验预期页面，避免页面变化后误操作。
3. 按调用请求标识去重。终端已处理但回执丢失时，重复请求返回原处理结果，不再次按下。
4. 区分“接受输入”与“输入已处理”；焦点移动返回当前焦点，确认操作关联平台事件与运行。处理回执与上报事件携带来源及关联标识。
5. 平台接入上述能力后，补齐持久请求去重、当前连接代次校验和结果查询，再开放发送。

模拟通过后可以验证终端软件交互链路；实体按钮电气、消抖和手感仍需物理操作。当前 MCP 的模拟请求失败是明确的待终端能力状态，不代表真机输入已验证。

## 执行与资源边界

设备动作沿已有串行通道执行，持续占用在自然结束或正常停止后释放。应用切换只释放空闲会话，不强制解除其他应用占用。忙时返回原因，由调用者正常停止或稍后重试；没有抢占、优先级调度和离线输入重放。
