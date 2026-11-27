# MCP 接入评估与改造

日期：2026-11-10。以当前工作区代码为依据，包含尚未提交的实现。本文是本轮 MCP 接入行为的现行说明；旧日期文档保留历史记录。编译、单元检查与前端构建不构成真机验收。

## 结论

原实现有较好的执行基础：用户范围隔离、创作/执行分权、运行与事件记录、请求幂等、素材自动准备、终端确认和 unknown 语义。主要短板是接入发现与开发导航：工具一次全量导出、契约缩小范围不彻底、Studio 业务与 workflow V2 的边界不明显、Lua 页面开发部署未进入 MCP、接入包存在过期说明。

本轮采用“场景导航 → 权限内能力摘要 → 单操作契约 → 查询/变更 → 结果核验”，复用原有业务服务。未改变设备协议、数据库结构和 Token 授权字段。

这是一种适合目前能力数量和客户端不确定性的设计选择，并非所有 MCP 的唯一最优形式。下一步应比较真实客户端的任务成功率与总成本，而不是只比较 tools/list 大小。

## 1. 功能体系与覆盖

| 功能域 | 当前实现及使用方式 | 改造前统一 MCP | 本轮接入 |
| --- | --- | --- | --- |
| 用户与设备 | 用户信息、认领/解绑、多设备、最后已知状态 | 已有 | 保留能力，devices/account 分组发现 |
| 普通展示 | 文字、内置或就绪自定义模板、图片、Canvas、预览、恢复主画面 | 已有 | display 分组；UI 模板名称与单模板字段分开读取 |
| 通知与播放 | 屏幕/播报/提示音/素材音频/灯光，逐通道结果，本地音频查询/停止 | 已有 | notification 分组；保留确认阶段与播放句柄限制 |
| 素材 | 小文件导入、图片/音频素材库、删除、预准备；内部同步/就绪检查 | 已有 | materials 分组；大文件仍走已有 HTTP 文件上传，避免二进制占上下文 |
| workflow V2 创作 | 完整 JSON、设备角色、动作、if、引用、review/save、修订 | 已有 | workflow 分组；定义 Schema、动作名称/单动作、模板名称/单模板、示例、规则、操作分别读取 |
| workflow V2 部署 | 持久安装、启停、卸载、默认应用、入口顺序/切换、断线恢复 | 已有 | 保留；指南明确 installed/enabled/triggerPageActive/busy 分别判断 |
| workflow V2 运行 | external 执行、设备/菜单事件、取消、持久等待和结果续接 | 已有 | 保留事件→runId→逐步确认的核验路径 |
| 细粒度交互 | menu_select、device_event、buttonBindings、具名 operations、exports | 已有，说明分散 | interaction 指南按列表/按键/复用操作/外部调用分流；实际输入以设备契约为准 |
| 外部自定义处理 | 处理器修订、受限执行端凭据、claim/renew/complete、等待点续接 | 已有 | processing 分组与指南；明确开发会话不等于持续在线执行程序 |
| Studio 业务编排 | BusinessDefinition、页面资源、环节、初始化、运行产物、候选校验保存 | 独立 HTTP 已有，统一 MCP 未列出 | business 分组的 studio_* 操作，复用 BusinessAuthoringService |
| Studio 部署运行 | 依赖预检、显式同步/对账、冻结安装、逐设备查询、外部触发、卸载清理 | 独立 HTTP 已有 | studio_* 适配 AgentDeploymentService；区分工作流运行查询 |
| Lua 自定义页面 | 受限绘图源码、多 custom.* 类型、设备字段契约、资源包、持久部署、重启核验、回退 | 未形成完整链路 | page_create_module/get_module/list/list_modules/deploy/deployments/restart/rollback |
| 页面展示信息编辑、设备模块删除 | 前端设备页面管理与 HTTP 服务已有 | 未开放 | 本轮继续由管理界面处理；不把每项管理操作自动加入 MCP |
| 底层功能调试 | 原始命令、二进制图像/音频、协议请求日志、存储调试、Canvas 过程回放 | 管理/调试 HTTP | 不开放任意原始指令；开发者仍使用 Studio 调试台 |
| Agent 自由提问/输入收件箱 | HTTP 路由存在，但服务明确 interaction_frozen | 不可用 | 指南明确不可用，不将路由存在视为能力支持 |
| 输入模拟、自动唤醒、离线重放 | 输入模拟返回 terminal_support_required；其余不支持 | 不可用 | 明确边界，不用别的动作伪造模拟成功 |

### 两套编排不能混用

workflow V2 与 Studio BusinessDefinition 是两套实际存在的领域模型，不是同一 JSON 的别名。

- workflow V2：workflow_*，使用 ref 对象、if、process、operations、持久应用入口；运行查 workflow_get_run。
- Studio：studio_*，使用 uis/flows、entry.kind、@运行产物、catalog 素材和冻结部署；运行查 studio_get_run。
- Lua 页面是设备层布局扩展，可被已支持该模板的展示或业务消费，不代替工作流引擎。
- 长期可以评估统一编排模型，但不能仅统一工具名称而掩盖执行语义差异。本轮通过前缀和场景指导消除歧义。

## 2. 对优秀 MCP 的评价标准

### 功能是否暴露：看任务闭环，不看 API 覆盖率

“功能是否可达”是必要维度，但不应该追求每个 HTTP API 一个工具。应检查用户任务是否能完成发现、读取、校验、保存、部署、观察、失败恢复。

例如页面开发需要源码保存、部署、查询、明确重启、就绪确认；只提供底层资源上传或 show_content 都不能构成闭环。另一方面，裸协议下发、任意设备原始控制、后台用户管理不应因为有接口就进入常用能力。

### 渐进式披露：既控制工具入口，也控制响应载荷

仅缩短工具描述不够；原 workflow_get_contract(action=...) 仍返回完整 Schema、所有模板和示例。标准工具分页主要解决列表传输，客户端可能取完全部页面后放入模型上下文，不能依赖它实现上下文预算。

本轮分层：

1. tools/list 固定4个入口，不随“解锁”改变工具列表。
2. nexus_guide(topic) 只返回一个场景，不自动注入全部手册。
3. nexus_discover() 只返回授权分组与数量。
4. group/query 每页最多8项摘要，不返回 inputSchema。
5. name 返回单个完整参数契约、annotations 和 callVia。
6. 工作流/Studio/展示模板继续按 section 或 sectionType 读取细节。

业务定义、运行详情、单个 Schema 仍可能较长，因为这些内容是编辑和核验的必要数据；素材和历史列表也仍有进一步分页空间。本轮没有宣称所有响应都有统一 token 上限。

### 指导是否准确：既给步骤，也说明证据与恢复

场景指南必须覆盖适用条件、最短路径、真实参数来源、确认点、故障分支和不可用边界。仅有“先查契约”不够，也不能把入队/保存/安装/加载说成用户已看到效果。

本轮提供 overview/display/workflow/business/interaction/custom_page/processing/diagnostics 八个主题。参数 Schema 仍由操作服务提供，指南不复制一套参数定义。返回值保留原始 error/detail 与后续动作；页面部署区分 awaiting_restart、active、runtime_failed、drifted，Studio 结果不会引导去查询 workflow 运行。

### 补充维度

- 可恢复：保持 requestId/idempotencyKey，响应丢失能找回；unknown 不盲目重试。
- 可验证：逐步骤、逐通道、逐设备报告，区分声明能力、在线就绪和物理效果。
- 权限一致：发现与执行都检查当前授权，权限撤销不能依赖旧目录继续调用。
- 可维护：优先复用业务服务和已有 Schema，场景指南与示例有明确代码依据。
- 可观测：应统计真实场景成功率、首个有效动作耗时、查询次数、总上下文、误调用/修复次数，不能只追求工具数量少。

## 3. 实现方案与协议选择

```mermaid
flowchart LR
    A[用户目标] --> B[nexus_guide 场景与边界]
    B --> C[nexus_discover 分组/关键词摘要]
    C --> D[nexus_discover name 单个契约]
    D --> E[nexus_read 查询]
    D --> F[nexus_execute 变更]
    E --> G[现有业务服务与设备能力]
    F --> G
    G --> H[原始结果与下一步核验]
```

| 固定工具 | 责任 |
| --- | --- |
| nexus_guide | 只读场景导航，不意味着指南中提到的操作都已授权 |
| nexus_discover | 只列当前权限内操作；无参数看地图，group/query 看摘要，name 看契约 |
| nexus_read | 仅接受声明为只读的操作，校验嵌套 arguments 后执行 |
| nexus_execute | 仅接受变更操作，校验嵌套 arguments 后执行；不可递归调用网关 |

统一地址仍为 `/api/v1/sdui/mcp/agent`，Bearer 用户 Token。发现内容随权限变化，每次执行重新读取当前授权目录。基础能力不需要创作/执行授权；Lua 源码保存复用 authoring，页面部署相关能力复用 execution；Studio 同样复用原有两类授权。未增加会话解锁状态，也未开放旧管理 URL 给用户 Token。

MCP 工具协议允许用工具执行查询与动作，服务器提供各自的输入 Schema；本轮固定外层 Schema，单操作 Schema 从发现返回并由服务器验证。这是应用层路由，不是 MCP 原生动态注册。[工具规范](https://modelcontextprotocol.io/specification/2025-11-25/server/tools)

Resources 适合应用选择上下文，Prompts 适合用户选择工作模板；二者可以成为增强入口，但不能假设每个客户端都会自动使用。因此本轮工具路径提供完整指导，不依赖客户端 Resources/Prompts 支持，也没有宣告未实现的能力。[Resources 规范](https://modelcontextprotocol.io/specification/2025-11-25/server/resources)、[Prompts 规范](https://modelcontextprotocol.io/specification/2025-11-25/server/prompts)

### 方案的代价

统一调用工具让 MCP 客户端失去“每个业务操作是独立顶层工具”的精细 UI、原生参数约束、逐工具审批和统计粒度。通过查询/变更两个入口保留粗粒度区别，服务端仍严格按原操作 Schema 校验；调用内容明确包含 operation。

若确定目标客户端支持可靠的工具检索与延迟加载，可比较直接导出领域工具、客户端按需检索的方案，获得更好的原生工具体验。本轮选择固定入口是为了在未知客户端下控制初始工具载荷；它增加首次发现的往返，不能仅凭目录缩小断言总效果更优。

没有通过 tools/list 分页伪装渐进披露，也不采用“调用工具后改变全局工具列表”的会话方案，以免不同调用方互相影响和缓存失效。

## 4. 连接与调用样例

MCP 客户端配置继续使用接入页导出的 mcp.json，不需要修改地址。重新部署后客户端需要刷新工具列表；旧 tools/call(name=workflow_save 等) 已被新的4入口替代，不保留旧工具通道。原独立 HTTP 仍服务脚本和平台现有调用，不属于 MCP 兼容通道。

```json
{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"nexus_guide","arguments":{"topic":"workflow"}}}
```

```json
{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"nexus_discover","arguments":{"name":"workflow_get_contract"}}}
```

```json
{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"nexus_read","arguments":{"operation":"workflow_get_contract","arguments":{"section":"example","example":"menu"}}}}
```

页面开发顺序：`nexus_guide(custom_page)` → 发现 page_create_module 并保存 UTF-8 源码 → page_deploy → page_deployments → 用户同意中断后 page_restart → page_deployments(active) → page_list(目标类型 available) → show_content 或工作流引用。源码编码和大小校验不等于 Lua 语法、manifest 和运行效果已验证，这些由终端加载/渲染决定。

## 5. 代码依据与改动位置

- [统一 MCP 控制器](../../../../src/main/java/com/zwbd/agentnexus/sdui/controller/AgentMcpController.java)：初始化说明及固定入口。
- [发现与调用网关](../../../../src/main/java/com/zwbd/agentnexus/sdui/agent/AgentMcpGateway.java)：当前权限目录、分组摘要、单契约、查询/变更限制、studio_* 适配。
- [场景指南](../../../../src/main/java/com/zwbd/agentnexus/sdui/agent/AgentMcpGuide.java)：八个开发/使用场景。
- [页面工具](../../../../src/main/java/com/zwbd/agentnexus/sdui/agent/AgentPageToolService.java)：复用资源编码、目录、持久发布和终端核验服务。
- [workflow 契约](../../../../src/main/java/com/zwbd/agentnexus/sdui/workflow/WorkflowV2AgentService.java)、[Studio 契约](../../../../src/main/java/com/zwbd/agentnexus/sdui/agent/BusinessAuthoringService.java)、[展示选项](../../../../src/main/java/com/zwbd/agentnexus/sdui/agent/AgentPresentationService.java)：载荷按需拆分。
- Studio 编辑器内部单次模型草稿生成没有发现循环，使用明确的内部 editorContract 聚合上下文，避免拆分 MCP 契约导致编辑助手缺少必要开发信息。
- 前端 `../sdui-studio-web/src/domain/agentBundle.ts`：导出包使用新接入说明，修正重连持久恢复、菜单和页面开发边界。
- 设备侧核对：`../SDUI-ESP32-S3/examples/lua_ui/main.lua`、`components/sdui_lua_ui/sdui_lua_ui.c`，未修改固件。

## 6. 验证与仍需观察的事项

本轮验证通过：后端编译，29项相关单元/控制器用例，前端 TypeScript 检查和 Vite 构建；检查脚本通过语法解析。相关命令：

```sh
./mvnw compile -Dmaven.test.skip=true -q
./mvnw test -Dtest=AgentMcpGatewayTest,AgentPageToolServiceTest,AgentSceneControllerTest,BusinessAuthoringServiceTest,BusinessEditorAssistantServiceTest -q
# 在 ../sdui-studio-web 内；环境通过 corepack 调用 pnpm
corepack pnpm build
```

MCP 检查脚本 `scripts/sdui-agent-mcp-check.py` 已更新到“初始化 → 四入口 → 分组 → 单操作契约 → 查询设备”的只读链路，可在运行服务且有测试 Token 时执行。本轮未读取用户私有 Token、未调用运行中的设备、未运行真实客户端/数据库/终端联调，未重启或部署设备。

使用当前生产工具定义的单元检查测得：全量发现方式的完整授权工具目录为61项，JSON UTF-8 大小42,011字节；固定4入口为3,138字节，减少约92.5%。完整授权后可按需发现97个操作，覆盖11个分组，生产目录检查未发现重名。这是工具目录序列化字节，不是 tokenizer 测量，不含后续指南、操作契约、业务数据和客户端额外包装。后续描述调整会使精确字节数略有变化，应以检查输出为准。

验证覆盖固定工具面、摘要不含 Schema、单操作契约、读入口拒绝变更、嵌套参数验证、原结果保留、发现后权限变化、分页、生产全授权目录无重名、两种运行体系的查询指引和失败语义，以及默认 workflow 契约不夹带 Schema/模板/示例。

后续优先按真实需求验证：

1. 真实客户端能否仅凭 MCP 完成菜单播放器、页面按钮操作、Lua 页面部署、外部处理、Studio 编排五类任务。
2. 每项记录成功率、总往返、总 token/上下文、schema 查询数、修复次数和终端确认结果，与直接领域工具方案比较。
3. 针对实际出现的大结果再加入素材/历史分页或步骤详情读取，避免在无证据时提前增加查询层级。
4. 当前语法和渲染主要在终端核验，若 Lua 开发失败率高，可增加与固件版本一致的离线检查/预览能力；不能以桌面 Lua 可执行冒充设备兼容。
5. 需要按操作独立审批的客户端，可考虑按领域或操作拆分顶层执行入口；真实开发任务成功率优先于“入口数最少”。


## 7. 实施补齐：读取、分页与错误恢复

在前述实现上继续补齐实际开发链路：

- `page_get_module(resourceId,offset?,count?)` 读取已有模块源码。平台通过当前租户资源仓储查找，校验资源类型、文件格式与 SHA-256；每次最多4000个 Unicode 码点，返回 total/nextOffset。中文与 emoji 不会因分段被切断。源码作为数据返回，不执行。
- `page_list` 默认每页8项摘要，省略字段定义和约束；`sectionType` 返回单个页面完整字段，保留 online/observation/available，避免将离线快照视为可执行能力。
- `page_list_modules` 每页8项，`page_deployments` 对最近20条历史分页；后者指定 deploymentId 时直接按用户、设备、部署ID查库，不受最近历史窗口限制。
- `nexus_discover(name=...)` 返回 invocationTemplate，明确空 arguments 需要按 inputSchema 填写；摘要页的 nextDiscovery 保留原 group/query 条件，防止翻页时漏掉筛选。
- 无效分组和脱离筛选条件的 offset 明确报错；执行参数错误返回 contractLookup，指向该操作的准确契约，不回显参数内容。
- 页面发布 requestId 的长度和字符格式写入 Schema 并在服务端校验；校验器补齐 number 的有限值/上下界和字符串 pattern 检查。
- 前端导出包同步源码修改、精确部署查询与目录分页说明。

本轮新增检查覆盖 Unicode 源码分段、页面摘要/详情边界、发布标识错误不触发部署、旧部署精确查询和 MCP 参数错误的契约恢复入口。共29项相关用例通过；前端仅执行类型检查和构建，没有运行前端测试。未部署运行服务，未执行设备操作。
