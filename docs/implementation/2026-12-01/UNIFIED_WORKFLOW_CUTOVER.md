# 统一工作流主链路切换

日期：2026-12-01。状态：主链路源码切换及本地专项检查完成，尚未发布或执行现有环境迁移，未做真实终端、完整应用及 AI/处理器联调。前一批安装实现见[终端安装与入口续接](UNIFIED_WORKFLOW_TERMINAL.md)。

## 当前唯一入口

Agent 通过四个 MCP 传输入口发现并调用 app_*；定义、不可变修订、角色绑定、冻结安装与运行分离。旧 workflow_*、interaction_*、studio_* 不再发现或调用。Studio/V2 的创作 HTTP、编辑助手、旧应用管理、旧外部触发和再次安装入口已撤下；保留历史部署读取、卸载及删除记录用于清理，不为旧定义提供转换或运行兼容。

设备启动恢复只使用 AppActiveBusinessSource 与 AppDeviceRecovery，从统一安装的冻结 projection 生成整机包；即使没有统一安装，也替换旧设备配置，避免继续运行历史规则。设备上报只路由到统一 App 与系统导航，不再回落到旧运行器。旧 V2/Interaction 的启动恢复与定时执行入口已退出。旧类和历史存储尚未全部物理删除，共享动作、录音、素材、作品及处理器服务继续复用；这不构成第二个公开业务模型。

```mermaid
flowchart LR
    Agent[Agent app_*] --> Definition[统一定义与修订]
    Definition --> Install[冻结安装与依赖预检]
    Install --> Pack[页面和规则整机投影]
    Pack --> Device[终端本地前缀]
    Device --> Route[统一入口与续接偏移]
    External[受限外部入口] --> Receipt[幂等回执与持久运行]
    Receipt --> Runtime[按安装 FIFO 运行]
    Route --> Runtime
    Runtime --> Shared[共享动作与处理器]
```

## 外部调用与凭据

app_external_grant / app_external_grants / app_external_revoke 以 installationId 和冻结 revision 管理凭据。entries 是定义中 type=external 的**入口名**，不是任意操作名。凭据只保存 SHA-256，秘密仅签发时返回；有效期1至365天。安装启用状态、修订、账号启用状态、凭据撤销与有效期均检查；运行进入队列后及每个后续检查点再次检查。撤销不能回滚已发生的设备或外部效果。

外部入口先按对应操作的 inputSchema 校验请求，再按 entry.with 中的 input 引用映射操作参数。由同一 AppRuntimeService 执行；不绕过映射直接调用内部操作。管理侧通过 app_runs 分页查找按钮、菜单和外部调用的运行，再用 app_run 读取详情。动态输入、实例状态写入、处理器输入及操作输出按实际值再次检查契约。

同一凭据下的 requestId、原入口、原输入绑定一个持久 runId。数据库事务锁定凭据行，将回执、运行和执行上下文一起提交后才入队；并发重复请求只生成一次运行，改变入口或输入返回 request_conflict。重复请求不会因队列拒绝或平台重启而创建新运行；排队／执行结果不明时保留 unknown，不自动重放效果。

| 方法与路径 | 请求及行为 |
| --- | --- |
| POST /api/v1/sdui/apps/{installationId}/entries/{entry}/invoke | credential、requestId、expectedRevision、input；返回原运行状态 |
| POST /api/v1/sdui/apps/{installationId}/runs/{runId}/query | credential；只能读取由同一凭据发起的运行 |
| POST /api/v1/sdui/apps/{installationId}/artifacts/upload | credential、base64；显式文件授权后的音频上传 |
| POST /api/v1/sdui/apps/{installationId}/artifacts/{artifactId}/content | credential；读取授权音频字节 |

示例：现有 app-example.json 的 externalLight 可授权 entries=["externalLight"]，路径中的 entry 也是 externalLight。expectedRevision 使用安装修订，不能使用较新的草稿修订。旧 /operations/{operation}/invoke 及旧 wfx_ 凭据不再接入。

## 音频与文件授权

allowArtifacts 默认为 false。授权后只允许上传非空、最多2MiB的22050Hz单声道16bit PCM；input 中的音频必须引用此凭据上传或获准读取的产物，不能凭同账号下的任意 artifactId 越权读取。查询本凭据的运行结果时，将明确返回的音频引用加入该凭据范围。没有文件授权仍可查询结构化结果，但不能下载字节。

录音输出从共享录音能力的 PCM 产物转存为统一文件，步骤、状态、检查点和结果只传递 {type:audio,artifactId}；转写时通过归属检查重新读取字节，不把 PCM/base64 写入运行 JSON。文件按同账号内容哈希去重；重复上传检查格式并延长可用期。

运行和等待检查点持有临时引用；完成、失败、取消和重启未知状态释放运行持有。写入实例状态的引用与状态更新处于同一事务，覆盖状态时替换持有，卸载时释放。默认文件保留7天；仍被状态等显式引用持有的产物不回收。取消不能撤销已运行的外部效果。

## 安装与恢复门禁

安装在设备命令跑道外执行逐动作能力检查、Lua 实际可用性检查、固定作品预检和固定 SD 素材准备，避免等待同步时占用设备跑道。动态素材引用仍在动作执行前准备，不承诺安装时知道未来输入。固定素材内容不可变，删除保护按安装冻结修订查询，包含停用但尚未卸载的安装，不读取新草稿。

restorable 标识冻结投影是否通过当前安装预检；pending/ready/failed 表示设备安装进度。预检失败取消旧投影的恢复资格并尝试移除规则，不能因较早快照存在而在重连后绕过预检。发送失败的有效投影可在重连时重试，逐设备确认后才允许运行；纯后台安装不需要终端规则。账号停用、Agent Token 撤销及外部凭据撤销也会阻止后续步骤。

当前 App 编译器仅下沉固定本机页面的严格连续前缀，其余步骤走平台运行器；不把草稿的候选下沉分析当作已安装的执行保证。共享协议具备的其他本地素材动作尚未全部接入 App 前缀编译，这是执行位置优化的后续项，不另开旧业务通道。

## 首页与前端

首页和顺序复用 sdui_terminal_scene_config。app_device_apps / app_device_inputs 查询统一安装与真实输入，app_device_configure 设置设备全部安装的顺序及 homeInstallationId，app_device_show 显示应用菜单。首页必须为已启用、已就绪且有固定原生页的安装；省略首页选择使用系统首页。

启动、重连和临时页面恢复只展示冻结的初始页面，不执行 open 操作；明确打开时才执行 open 入口。旧 home_demo 及 SDUI_HOME_BUSINESS_ID 不再参与恢复，也不自动转换。系统首页与外部 Agent Hook 保留；选用业务首页时不伪造其 Hook 渲染。

管理界面 /businesses 为统一定义只读查看、安装和运行查询；终端应用面板管理统一安装的启停、排序、打开和首页选择。旧部署页面标为历史部署，移除再次安装与旧外部凭据导出按钮，仍支持查看和清理。

## 迁移与验证

V55 保留前一批页面投影与运行上下文；共享处理任务模型修复在 V55 应用后补入，落在增量 V55_1（V55 已在本地库应用，不再改动其内容）。V56 新增统一外部凭据、请求回执、凭据产物范围、产物持有唯一索引、设备首页选择和 restorable 门禁。产物持有重复行按同一语义去重；不删除作品、字节或历史业务记录；旧 V2 待执行任务及等待检查点标记取消，worker 只领取统一 App 任务，避免旧任务在切换后继续执行。必须先应用 V55/V56 后运行新代码。

本轮本地验证：

- 后端专项：AppExternalServiceTest、AgentMcpGatewayTest、AppRuntimeServiceTest、AppArtifactServiceTest、AppInstallationServiceTest、AppTerminalCompilerTest、BusinessMaterialContextTest。覆盖权限撤销、入口与文件范围、回执复用、音频字节与引用转换及续接不重放等。
- 临时 PostgreSQL 16：运行真实 V16、V34、V35 和 V50至V56（含 V55_1）SQL，平台用户及旧运行表使用最小前置夹具；AppExternalDatabaseTest 验证并发回执只创建一个运行、参数冲突、凭据撤销、统一处理任务入库、产物引用与回收、首页持久化、预检失败禁止恢复。数据库与 schema 均隔离，没有连接现有环境；结束后关闭临时实例。
- 前端 pnpm build 包含 TypeScript 检查；未运行前端测试。
- 上述不等于完整 Spring 应用启动、生产迁移、真实设备、网络故障、AI 提供方或外部 worker 验收。

剩余工作是休眠旧类的物理清理、本地素材前缀优化，以及完整应用／设备联调；当前切换不宣称这些已完成。
