# AgentNexus 项目总览

长期整体基线见[项目实现说明与业务指南](../implementation/PROJECT_BASELINE_GUIDE.md)，核心业务模块见[业务配置模块设计基线](../modules/business-configuration/BASELINE.md)。首次阅读优先使用这两份文档；本文保留为简要导航，其中部分早期状态与台账链接需结合新基线理解。

## 定位

AgentNexus 是 Java 17 / Spring Boot 的 SDUI 终端平台后端。它管理 v2 设备连接、能力、业务环节、Section UI、音频和业务运行记录；AI Agent、MCP、对话与 DrawThings 是可选的平台能力。

系统当前由服务端驱动终端 UI，不包含独立的前端工程，也不包含计费、订单或订阅功能。

## 运行时边界

```text
终端 ── WebSocket (/ws/sdui/v2) ──> SDUI v2 接入层
                                   ├─ 设备、能力、遥测
                                   ├─ Section 主视图 / 图片 / Canvas / 音频
                                   └─ 业务环节部署与运行时
                                           └─ 平台能力（TTS/STT、AI、MCP 等）

HTTP 客户端 ── REST / SSE ──> 管理与调试 API
```

主要实现目录：

| 目录 | 职责 |
| --- | --- |
| `sdui/` | v2 设备接入、能力目录、Section、业务编排、调试与音频。 |
| `sdui/v2/` | 唯一设备协议通道，端点 `/ws/sdui/v2`。 |
| `sdui/device/` | 设备实体、仓储、认领、在线状态与遥测管理。 |
| `sdui/orchestration/` | 业务定义、校验、编译、部署、续接与运行记录。 |
| `ai/` | Agent、对话、MCP。 |
| `drawthings/` | 本地 DrawThings 图像生成接入。 |
| `security/` | 认证与 JWT。 |
| `common/` | API 响应、异常与上下文等公共能力。 |

## 权威来源与维护规则

| 主题 | 权威来源 |
| --- | --- |
| HTTP 请求、响应与鉴权 | 运行中的 Swagger/OpenAPI，其次是 `*Controller`。 |
| LCD_085 设备 wire（文本与二进制） | `docs/sdui/terminal/`（接入指南与模拟脚本）；平台现状见 `sdui/v2/`。 |
| 平台待改造差距与确认项 | `docs/sdui/TERMINAL_CONTRACT.md`（C/M 编号）与 `docs/sdui/DELIVERY_CHECKLIST.md`。 |
| 业务构建 | [业务模型](sdui/BUSINESS_MODEL.md) 与 [业务构建](sdui/BUSINESS_BUILDING.md)；现行代码见 `sdui/orchestration/`。 |
| 设备能力 | 终端 `CapabilitySchemaV2`；v2 Section 模板元数据由 `sdui/v2/display/V2SectionCatalog` 提供，设备可用类型由 Schema 限定。 |
| Section Java 数据模型 | `sdui/v2/display/` 的 v2 展示模型与完整 Section map。 |
| 工作流执行语义 | `sdui/orchestration/`（唯一业务环节模型；部署快照驱动运行时续接）。 |

变更以上来源时，应在同一变更中更新 SDUI 五份活跃文档中的对应内容；设计尚未实现时写入交付台账或《业务构建》待裁决区，不再新增平行提案文档。不要在文档或示例中写入真实凭据。

## 文档导航

- [SDUI 文档入口](sdui/README.md)
- [平台重构指南](../sdui/PLATFORM_REFACTOR.md)
- [端云契约](sdui/TERMINAL_CONTRACT.md)
- [业务构建](sdui/BUSINESS_BUILDING.md)
- [交付台账](../sdui/DELIVERY_CHECKLIST.md)
- [HTTP API](API_REFERENCE.md)
