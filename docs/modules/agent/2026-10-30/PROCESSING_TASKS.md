# 自定义处理任务与工作流续接

平台通过持久处理任务连接设备工作流与用户自定义程序。开发 Agent 使用 MCP 登记处理器、编排应用并部署；执行端持续主动连接平台领取任务、提交结果。终端仍只连接平台，用户不需要公网 IP、域名或对外开放端口。

## 当前实现

处理器声明具名的 JSON 输入、JSON 输出、修订和是否允许安全重试。工作流通过 process 环节交出阶段结果；平台保存剩余流程和必要上下文，释放工作线程及设备执行保留，等待结果。执行端提交结果后，平台校验输出并续接原来的同一次运行，不重新执行录音、STT或其他已完成步骤。

已支持顶层动作、条件分支和具名操作内部的等待，保留各自输入与步骤结果作用域；连续多个处理环节可以依次等待。输入输出每次最多64KiB，等待上下文最多512KiB，等待时长1至3600秒。运行内音频对象不跨等待点保存，须先转写为文字；跨等待点继续引用先前音频会被校验拒绝。

处理器修订保存独立快照，应用引用明确修订。更新处理器不会悄悄改变已部署应用的契约；不同修订执行端只领取对应修订任务。处理器停用会阻止该处理器所有修订的执行端访问。

## Agent 开发闭环

1. processor_get_contract 读取契约，processor_list 查询已有处理器、输入输出、启用状态及近期在线执行端数。
2. processor_get 可读取当前或指定历史修订，processor_save 登记处理器。新建 expectedRevision=0；更新使用当前修订。retrySafe 默认建议 false。
3. processor_worker_create 签发指定处理器修订的受限凭据；凭据只在签发时返回，数据库只保存摘要。processor_worker_list 查询元数据，processor_worker_revoke 撤销访问。
4. Agent 编写自定义处理函数并交给用户的执行环境运行；模型 API Key 等通过执行环境显式提供，不写入工作流或任务输入。平台不上传、执行或托管用户代码。
5. workflow_get_contract(example="processing") 获取语音处理示例，workflow_review/save/enable 完成应用编排和部署。
6. workflow_get_run 查询等待、结果就绪或结束状态；processing_get_task 查询任务输入、输出、状态和原因。

开发 Agent 正在工作时，也可使用 processing_claim、processing_renew、processing_complete，以自己的已注册执行端身份调试。它们使用 workerId，不需要再次传输执行端密钥，但仍检查用户归属、处理器、有效期及撤销状态。MCP 调用不会让已关闭的 Agent 自动上线。

## 一个处理环节

```json
{
  "id": "answer",
  "type": "process",
  "processor": "dialogue",
  "processorRevision": 1,
  "with": {"text": {"ref": "steps.stt.text"}},
  "timeoutSeconds": 300
}
```

后续通过 `{ "ref": "steps.answer.reply" }` 使用返回文字。dialogue 的输入可声明必填 text 字符串，输出声明必填 reply 字符串；如果后续用 audio.speak，reply 应限制在500字符内。处理器可调用模型、数据库或其他业务服务，平台只依照契约处理JSON结果。

仓库示例使用现有的定时录音、STT和TTS，需要相应服务实际可用。按住说话、再次按键结束录音的完整 MCP 编排尚未在本轮开放；按键模拟也仍需终端配合。

## 无公网服务的执行端

提供 scripts/workflow_worker.py，只依赖 Python 标准库。用户准备含有 `handle(input: dict) -> dict` 的文件，然后在环境中设置 WORKFLOW_WORKER_CREDENTIAL，启动：

```sh
python3 scripts/workflow_worker.py --base-url https://你的平台地址 --handler /你的路径/handler.py
```

scripts/examples/workflow_echo_handler.py 是原样回传文字的连通示例，不会调用模型。模型、业务实现及其依赖由用户自己的处理函数提供。执行程序不自动安装依赖、不持久保存平台凭据、不记录任务正文。

执行器每秒尝试领取任务，每20秒续租；处理结束后重试提交同一结果，不重新运行处理函数。提交结果无法确认或遭拒时退出，避免下一轮轮询把同一任务再次执行。

执行端 HTTP 接口：

- POST /api/v1/sdui/processing/worker/claim，正文为 credential、instanceId。
- POST /api/v1/sdui/processing/worker/renew，正文为 credential、taskId、leaseToken。
- POST /api/v1/sdui/processing/worker/complete，正文为 credential、taskId、leaseToken，以及 output 或 error 二选一。

凭据放正文，不能放URL。一个执行端凭据只供一个运行实例使用，每次程序启动产生新的 instanceId。同一实例丢失领取响应后重试返回原租约；新实例不能直接继承旧实例的有效租约，避免崩溃重启后重做未知效果。没有任务返回 available=false，不建立入站连接；当前采用轮询，未实现长轮询或WebSocket通知。

## 状态与失败处理

任务依次为 pending、leased、completed，或进入 failed、expired、unknown、cancelled。租约为60秒，处理超过租约需要续租。执行端近期是否在线仅作观测，不能当成业务成功证明。

默认租约丢失标 unknown，不自动重投；只有 retrySafe=true 才在总期限内有限重投，最多领取3次。这不能保证任意外部副作用只发生一次，允许重投的处理器仍应使用 taskId 做业务幂等。重复提交相同结果只确认一次，不产生第二次续接；不同结果返回 result_conflict。取消、过期、租约失效或凭据撤销后的结果被拒绝。

业务等待期间同一应用不接受另一条并发交互，但不持续保留设备执行位置；用户可以切换应用。结果到达后必须重新检查用户授权、设备归属、部署修订、在线与初始化状态、前台以及资源是否正常释放。切走应用后结果进入 result_ready，需要打开应用并 workflow_resume。独立外部工作流的页面发生变化也需显式继续。不会为回来的结果抢占设备或自动补执行旧动作。

应用停用、卸载、设备解绑、用户取消会使等待点失效。开发凭据触发的独立运行在凭据撤销后取消；已部署应用仍归用户，开发凭据撤销不会卸载应用。

服务重启保留 waiting/ready 检查点和任务。续接已开始但尚未再次形成等待点的运行，若服务重启则标 unknown，不重放可能已执行的动作。等待结果也有总有效期，超时后不再激活设备。

## 本轮范围

已实现通用任务桥接、作用域受限执行端、持久等待与续接、MCP 开发和调试工具、本地执行器。现有 STT/TTS 等内置步骤可以与 process 组合。

未实现平台托管代码、模型连接配置界面、通用对话记忆、连续语音、按住说话控制、主动唤醒外部 Agent，以及长轮询或WebSocket任务推送。它们不影响自定义程序主动接入和 JSON 阶段结果的闭环。
