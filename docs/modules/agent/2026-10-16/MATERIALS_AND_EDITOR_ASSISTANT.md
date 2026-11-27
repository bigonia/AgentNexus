# 临时素材消费与编辑器助手

日期：2026-10-16。状态：第三阶段实现，连接已有设备操作和业务创作服务，无新增数据库迁移。实际模型服务、浏览器操作和真实终端仍需联调。

## 临时显示与播放已有素材

沿用设备操作 Token 和 `/api/v1/sdui/mcp/agent`，不要求业务编辑或部署授权。素材查询不要求场景会话；执行设备操作前仍须 `connect_agent`，后续携带其 `sessionId`，HTTP 使用 `X-Agent-Session-Id`。

| MCP 工具 | HTTP | 用途 |
| --- | --- | --- |
| `list_materials(valueType)` | `GET /api/v1/sdui/agent/materials?valueType=image` | 按 image/audio 参数类型查询账号素材，其他类型为空 |
| `get_material(resourceId)` | `GET /api/v1/sdui/agent/materials/{resourceId}` | 账号内素材详情 |
| `show_material(deviceId,resourceId,sessionId)` | `POST /api/v1/sdui/agent/devices/{deviceId}/material/image`，body 为 `{resourceId}` | 场景内本地图片显示 |
| `play_material(deviceId,resourceId,sessionId)` | `POST /api/v1/sdui/agent/devices/{deviceId}/material/audio`，body 为 `{resourceId}` | 接受本地音频播放，返回 `detail.playbackId` |
| `get_material_playback(deviceId,playbackId,sessionId)` | `GET /api/v1/sdui/agent/devices/{deviceId}/material/audio/{playbackId}` | 查询本会话发起的播放记录 |
| `stop_material_audio(deviceId,playbackId,sessionId)` | `POST /api/v1/sdui/agent/devices/{deviceId}/material/audio/{playbackId}/stop` | 停止本会话发起的播放 |

素材引用在执行时由平台解析；调用方不填写 hash、SD 路径或冻结信息。复用业务素材类型、设备能力及可信清单检查，未就绪明确失败，不自动同步或在线回退。需要准备资源时使用独立授权的部署工具或设备资源管理入口。

图片通过场景感知的本地显示链路发送，携带平台 Agent 场景身份；只有确认 `displayed` 后更新屏幕与 Agent 保存画面。临时画面的恢复、主页面归属和业务初始化继续由场景服务处理。

音频开始只等待接受确认，不长时间占用设备队列。返回的 `playbackId` 是当前 Agent 操作的独立句柄；终端请求和播放任务由平台内部关联。成功不代表播放完成，使用查询结果的 `state/phase/error` 判断实际状态，`unknown` 不能当作成功结束。

查询和停止同时校验客户端、场景会话、操作句柄；停止还校验原终端请求的音频占用及连接代际。旧会话、旧句柄、换连接或被替换的播放不能停止新业务音频。停止期间用独立占用标识保护，即使原播放的完成事件同时到达，也不能在停止确认前插入新音频；停止失败恢复原占用，保持保守保护。

普通 Agent 操作不会替换其他音频。播放和结果未知期间阻止普通场景切换；需要停止时使用专属音频控制入口，确认完成/停止后再释放 Agent 会话。查询的是平台播放记录，终端状态事件与既有轮询负责更新，不将无记录当作完成。服务重启后的场景会话需要重建；临时控制句柄保存在进程内，历史恢复通过已有资源管理入口处理。

设备能力档案新增素材操作及确认点；接入包包含 `MATERIALS.md`。失败响应也可携带 `detail.playbackId`，用于恢复开始状态未知的操作。

## 编辑器内助手

业务编辑页顶部新增“编辑助手”。选择平台已配置模型，输入修改要求，生成候选并查看差异、配置问题和完整定义，然后“应用到草稿”。保存与部署继续使用编辑器已有按钮。

生成请求携带当前浏览器未保存草稿，而不是只读取服务端定义。模型上下文包括同一业务编辑契约、当前校验问题，以及图片和音频各最多 100 条素材；已有草稿引用也可以保留。模型调用是独立的普通请求，不带工具回调、聊天记忆或可写 advisor，不能由模型直接保存、同步或部署。

服务端在模型调用前后使用现有候选校验；差异针对发送时的浏览器草稿计算。模型输出必须是单个完整 JSON 对象，尾随额外对象或非对象输出拒绝解析。校验不通过、业务身份不匹配或服务端修订发生冲突时不能应用。

浏览器记录业务 ID、保存修订、本地编辑代次、路由代次及完整草稿快照。生成期间发生人工编辑、保存、离开再返回或切换业务，旧候选不再允许直接应用；即使人工编辑后又撤回原值，本地编辑代次仍使旧请求失效。父编辑器在应用瞬间再次检查。取消等待或新请求会让旧响应失效。

应用只替换当前草稿并标记未保存，不改变已部署快照；后续保存仍执行既有修订并发保护。生成前已存在的未保存修改保留在输入中，不会被服务端旧定义覆盖。

助手接口要求登录身份：`GET /api/v1/sdui/editor-assistant/models` 和 `POST /api/v1/sdui/editor-assistant/proposals`。独立 Agent Token 的设备、编辑或部署权限不隐式开放模型生成接口。助手不新增模型配置，未配置模型时页面提示先配置。

## 验证

本轮专项覆盖：会话与播放归属、原连接代际停止、未知开始状态保留句柄、停止失败占用保护、完成/停止并发、素材显示与音频原有链路、场景恢复、未保存草稿生成、候选差异、模型 JSON 解析和前端草稿失效。

```sh
./mvnw -q -Dtest=BusinessDraftGeneratorTest,AgentMaterialPlaybackServiceTest,BusinessEditorAssistantServiceTest,AgentSceneControllerTest,ResourceConsumptionAdmissionTest,ResourceConsumptionRecoveryTest,BusinessAuthoringServiceTest,BusinessMaterialPlayerTest,ResourceImageDisplayServiceTest,TerminalSceneRuntimeTest,AgentAuthoringAuthorizationTest test
```

前端目录执行：

```sh
node --test scripts/business-assistant.test.mjs scripts/agent-authoring.test.mjs scripts/business-draft.test.mjs
npm run typecheck
npm run build:test
```

本轮后端专项 56 项、前端回归 15 项通过；前端类型检查与构建通过。

模型测试使用模拟 ChatModel，不发起付费模型请求；音频与终端测试使用模拟响应。上述检查不代表真实模型生成质量、浏览器视觉或实机播放效果已经验收。
