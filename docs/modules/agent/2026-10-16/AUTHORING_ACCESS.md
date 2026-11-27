# Agent 业务创作接入

> 当前接入方式（2026-11-24）：本文保留下方首期设计记录。独立 authoring、deployment MCP 已移除；统一使用 `POST /api/v1/sdui/mcp/agent` 和用户 Bearer Token，通过 `nexus_discover` 查询已授权操作，再调用 `nexus_read` / `nexus_execute`。当前凭证默认启用业务编辑与自动化执行权限，接入包只导出一个 MCP 服务；无需重新签发 Token 来访问旧 MCP 地址。详见 [当前 MCP 能力](../2026-10-30/MCP_CAPABILITIES.md)和[凭证说明](../MCP_CREDENTIALS.md)。下方旧工具名与示例不得直接作为当前 MCP 调用契约，应以发现结果为准。

日期：2026-10-16。状态：首期已实现，已通过编译与专项自动检查；尚未完成数据库迁移实测、浏览器操作和实机验收。

## 开通与能力边界

在前端“Agent 接入”勾选“新 Token 允许读取、创建和修改当前账号业务”，生成 Token 并下载接入包。包内新增 `agentnexus_authoring` MCP 服务和 `AUTHORING.md`。未勾选时仅导出设备操作 MCP；已有设备 Token 不会自动获得编辑权限，需生成新 Token。

凭据仍长期有效直到撤销，后端只保存摘要。创作入口接受登录 JWT，或显式授权编辑的独立 Agent Token。账号来源使用认证身份，不允许用 `X-Space-Id` 改写。业务与素材按账号查询；按 ID 读取也带显式账号条件。

新增数据库迁移 `V23__agent_authoring_grant.sql`，为 `sdui_agent_token` 增加 `authoring` 布尔列，默认 false。正常启动由 Flyway 执行；启动前应先部署包含该迁移的后端。

业务编辑授权仅开放创作，不含资源同步或部署安装。资源准备与部署现已通过独立授权开放，见 [部署接入说明](DEPLOYMENT_ACCESS.md)。素材上传/删除仍未接入。临时本地素材消费与编辑器内助手已接入，见 [第三阶段说明](MATERIALS_AND_EDITOR_ASSISTANT.md)。人工编辑器继续读取同一份已保存业务；外部 Agent 读取不到浏览器未保存草稿。编排草稿的生成由调用方 Agent 完成，平台提供契约、校验和保存服务，无需增加平台模型调用。

## 接入地址与工具

- MCP：统一使用 `POST /api/v1/sdui/mcp/agent`；原独立创作入口已移除。
- HTTP 契约：`GET /api/v1/sdui/agent-authoring/tools`。
- HTTP 调用：`POST /api/v1/sdui/agent-authoring/{工具名}`，请求体为工具参数。

两种入口均使用 `Authorization: Bearer <凭据>`，工具共用应用服务。

| 工具 | 参数 | 返回/用途 |
| --- | --- | --- |
| `list_businesses` | 空对象 | 当前账号业务与修订号 |
| `get_business` | `businessId` | 已保存完整定义和修订号 |
| `get_authoring_contract` | 可选 `deviceId`、`action` | 定义 Schema、动作输入输出及参数、页面模板、触发源、素材来源约束与编辑规则 |
| `list_materials` | `valueType` | 图片或音频素材；其他类型为空 |
| `get_material` | `resourceId` | 素材详情；存在不代表目标设备已就绪 |
| `review_business` | `businessId`、`expectedRevision`、`definition` | 规范定义、结构化差异、实际修订、是否冲突、校验问题 |
| `save_business` | 同 review | 校验通过且修订匹配才保存，返回新的修订号 |

先查询相关契约，再构造候选；不把设备协议命令拼入业务。`get_authoring_contract` 的设备参数会检查账号归属。省略设备时读取通用创作契约，不能据此认定设备实际支持全部动作。

## 最小使用示例

先通过 `list_materials(valueType=image)` 和 `list_materials(valueType=audio)` 选择真实素材 ID。以下候选会在初始化时显示图片，提供一个可外部调用的音频播放入口。业务 ID 建议使用 `biz_` 加随机标识，避免重名。

向 `review_business` 提交：

```json
{
  "businessId": "biz_replace_with_random_id",
  "expectedRevision": 0,
  "definition": {
    "name": "欢迎与音频播放",
    "description": "初始化展示欢迎图，外部入口播放固定音频",
    "devices": {"local": {}},
    "uis": [],
    "flows": [
      {
        "key": "welcome",
        "entry": {"kind": "initialization"},
        "steps": [{
          "target": "local",
          "action": "image.show",
          "with": {"image": {"source": "catalog", "resourceId": "替换为图片素材ID"}}
        }]
      },
      {
        "key": "play",
        "entry": {"kind": "external", "name": "play_audio", "values": {}},
        "steps": [{
          "target": "local",
          "action": "audio.play",
          "with": {"source": {"source": "catalog", "resourceId": "替换为音频素材ID"}}
        }]
      }
    ]
  }
}
```

`review_business` 不写库。检查 `revisionMatches` 和 `validation.ok`，将返回的规范 `definition` 配合相同 `businessId`、`expectedRevision` 提交给 `save_business`。新建修订为 0；修改时先读当前修订。保存后仍需在现有部署入口选择设备并准备素材。

规范化会对声明 `target` 的交互模式启用 mirror；仅声明 local 时关闭 mirror，与人工编辑模式一致。`changes` 使用 JSON Pointer 路径和 add/remove/replace，包含修改前后值，用于展示差异，不能直接当成可顺序执行的 JSON Patch。

校验返回 `deviceCompatibilityChecked=false`，只代表定义结构与配置规则检查，未验证真实设备能力、资源清单或其他业务已占额度。部署阶段继续进行冻结与安装检查。

## 冲突与错误

HTTP 成功为 `{ok:true,result:...}`；失败使用真实状态码及 `{ok:false,error,reason,nextAction}`。

| 状态码 | error | 处理 |
| --- | --- | --- |
| 400 | `invalid_arguments` | 修正参数、未知字段或无法解析的配置 |
| 404 | `not_found` | 重新发现账号内业务、素材或设备 |
| 409 | `revision_conflict` | 重新读取已保存业务，合并并重新校验 |
| 422 | `invalid_candidate` | 根据 `review.validation.problems` 的位置和建议修复 |

MCP 工具失败返回 `isError=true`，同样的错误对象位于 `structuredContent`。校验候选本身是一次查询：即使配置有错，review 也正常返回问题清单；save 则拒绝保存错误候选。

顶层和模型节点未知字段拒绝处理；不接受会被编解码丢弃的入口字段。素材引用不接受 `frozen` 或 `field`，内容身份由后续部署重新解析和冻结；文本绑定使用普通文本或运行产物。修订在预检查后如再次变化，既有保存事务仍会拒绝覆盖。

## 验证

```sh
./mvnw -q -Dtest=BusinessAuthoringServiceTest,AgentAuthoringAuthorizationTest,BusinessAuthoringControllerTest test
```

前端目录执行 `node --test scripts/agent-authoring.test.mjs`、`npm run typecheck` 与 `npm run build:test`。本次后端专项 15 项、前端授权与导出回归 3 项均通过，前端类型检查和构建通过。专项检查覆盖候选不写库、镜像规范化、校验拒绝、修订冲突、素材冻结字段拒绝、未知字段拒绝、设备归属、Token 范围及 HTTP/MCP 响应。未进行完整测试套件或真实终端联调。

## 反馈优化补充（2026-10-16）

新增 `delete_business(businessId)`，复用平台删除规则：存在部署记录时拒绝，需通过 deployment 工具卸载并删除记录后再删除定义。此工具声明 destructiveHint；save_business 同样标记为会覆盖定义的修改操作。所有工具增加 outputSchema，MCP 保留 JSON 文本与结构化结果。部署触发与回收流程见 [部署接入](DEPLOYMENT_ACCESS.md)。
