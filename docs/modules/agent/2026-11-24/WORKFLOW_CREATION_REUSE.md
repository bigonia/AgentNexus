# 工作流复用灯光与 Canvas 作品

## 当前实现

同一份平台作品可以用于 Agent 直接调用、工作流 V2、Studio 业务和临时互动。调用方固定引用不可变 `creationId`，不把帧数组再次复制到每个流程。作品管理位于 `resource.creation`，沿用已有 `sdui_creation` 表，本轮不新增数据库迁移。

| 内容 | 保存与复用方式 | 执行前准备 |
| --- | --- | --- |
| 灯光序列 | `light_sequence` 作品，`light.sequence` 动作 | 检查硬件支持、命令、灯数、帧数、时长及消息体大小 |
| Canvas | `canvas` 作品，`display.canvas` 动作 | 检查设备尺寸、色深、帧率，完整渲染后才打开画布 |
| Lua 页面 | 保持已有模块库；通过 `display.section` 展示已声明页面 | 模块先部署激活；检查页面及字段，在线预检拒绝不可用模块，不隐式重启 |
| SD 图片／音频 | 保持已有素材库和 `resourceId` 动作 | 自动准备并核对设备副本 |

灯光与 Canvas 的作品解析、运行参数覆盖和执行由 `CreationExecutionService` 共享。Canvas 的预览、预检和有序发送复用 `CanvasExecutionService`。工作流不调用 Agent MCP 工具，也不复用 Agent 的异步请求记录来作为工作流运行记录。Agent 使用既有会话和审计包装，工作流使用自身运行及取消机制，Studio 保留自己的场景 ID 和屏幕归属。

## 创作与版本

1. `get_creation_contract(kind)` 读取一种内容契约；Canvas 可先 `preview_canvas`。
2. `save_creation` 保存，取得 `creationId`；`list_creations/get_creation` 查找和读取。
3. 直接使用调用 `use_creation`，流程使用下面两个动作。

每个 ID 对应固定内容与 SHA-256。编辑另存新 ID，可用 `derivedFrom` 记录来源；旧 ID 不随编辑变化。工作流安装冻结的定义与 Studio 冻结计划保留这个固定引用，不额外复制帧数据。更新效果需要修改 ID、保存新修订并重新安装／部署。

`creationId` 必须是固定字符串，工作流 V2 也接受 `{ "literal": "ID" }`。不接受 `ref` 或 Studio 的 `@产物` 动态选择作品。亮度、循环次数可以用运行时参数覆盖，覆盖不修改保存内容。

工作流 V2 的 `workflow_review` 返回 `creationDependencies`（ID、类型、内容摘要），并验证归属、类型及已知设备能力。没有设备能力时明确标记兼容性未检查；执行时仍要求设备在线并完成握手。Studio 编译按实际本机／对端设备检查依赖，安装时再以当前能力预检。版本缺失或类型不符直接拒绝，不回退到其他作品。

## 工作流 V2

通过 `workflow_get_contract(section=action,action=light.sequence)` 或 `action=display.canvas` 按需读取参数。完整示例可用 `section=example,example=creations` 获取。以下占位符需要替换为实际设备 ID 和已保存作品 ID：

```json
{
  "name": "复用灯光与画布",
  "devices": { "local": "REPLACE_DEVICE_ID" },
  "trigger": { "type": "external" },
  "actions": [
    {
      "id": "light",
      "type": "call",
      "device": "local",
      "action": "light.sequence",
      "with": { "creationId": "REPLACE_LIGHT_CREATION_ID", "repeat": 3, "brightness": 60 }
    },
    {
      "id": "canvas",
      "type": "call",
      "device": "local",
      "action": "display.canvas",
      "with": { "creationId": "REPLACE_CANVAS_CREATION_ID" }
    }
  ]
}
```

`light.sequence` 只接受 creationId 和可选 repeat/brightness；repeat=0 无限循环，省略时使用作品值，作品未声明则终端默认1。`display.canvas` 只接受 creationId，工作流不加入 Agent 临时展示的 durationSeconds。

先 review/save；external 通过 run 执行，device_event/menu_select 通过 enable 安装。具名操作、分支和按钮绑定复用现有语法，不引入第二种定义。

V2 另支持 `light.sequence.stop`，with.end_action=hold/off，默认hold。无运行序列时是无操作；全部熄灭使用已有 `light.off`。

## Studio 业务

动作目录包含 `light.sequence` 和 `display.canvas`。在环节的 steps 中使用：

```json
[
  { "target": "local", "action": "light.sequence", "with": { "creationId": "REPLACE_LIGHT_CREATION_ID", "repeat": 3, "brightness": 60 } },
  { "target": "local", "action": "display.canvas", "with": { "creationId": "REPLACE_CANVAS_CREATION_ID" } }
]
```

这不是工作流 V2 JSON；Studio 不接受 type=call/device/ref 语法。作品 ID 固定填写，亮度和次数仍可按 Studio 的值语法引用产物。编辑器将 ID 标为“作品版本 ID”，不提供该字段的动态引用入口。当前作品通过 Agent 工具管理，编辑器填写取得的固定 ID。

两个动作始终留在平台执行，由终端事件上报后平台下发，不能编入终端本地 binding。既有 `canvas.play`（图片帧序列）继续处理其原有输入，不将它与绘图作品格式混用。

## 结果和取消边界

- 灯光只确认命令已处理，不保证灯珠已经刷新，也不等待序列播放结束。随后执行 Canvas 时灯效可以继续播放，不承诺跨通道精确同步。
- Canvas 确认有序传输及关闭回执，不声明物理屏幕显示验收完成。所有帧先渲染校验，再开始发送。
- 运行记录包含 creationId、kind、contentSha256 和各通道的确认点。
- 取消只阻止后续步骤／Canvas 发送检查点；已经接受的灯光不会因流程结束或取消而自动关灯。需要停止时显式使用停止／关灯动作。
- 排队期间连接代次变化则拒绝执行，不在重连后自动重放旧作品请求。
- 不增加终端存储、状态查询、执行事件或新传输通道。断网本地按键自主播放作品仍需要另外的终端能力，不属于本轮实现。

Lua 模块的部署激活生命周期继续独立；`display.section` 引用当前已激活的页面类型，不等同于把 Lua 模块装入本轮作品库或自动切换模块版本。

## 验证

后端相关单元测试及编译、前端类型检查和构建。覆盖固定引用、类型和归属、按次覆盖不修改源数据、执行前校验、队列连接变化、Studio 平台执行及无 Agent 前台的 Canvas 场景。未执行部署、数据库集成或真机联调。
