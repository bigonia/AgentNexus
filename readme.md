# AgentNexus

AgentNexus 是面向智能终端的 Server-Driven UI（SDUI）后端。终端仅通过 `/ws/sdui/v2` 接入；服务端依据终端能力下发 UI、命令和音频，并由有序业务环节将终端交互与平台能力编排为可运行流程。

## 快速开始

运行环境：JDK 17、PostgreSQL 15+（使用 RAG 时需 pgvector）。开发默认配置可直接启动：连接本机 `rag_db`，使用配置文件中的本地开发凭据和仅供本地使用的 JWT key；Flyway 启动时按 `src/main/resources/db/migration/` 执行增量迁移（当前至 V50），随后 Hibernate `validate` 检查映射。PostgreSQL 需预装 pgvector，数据库用户需有创建扩展的权限。bootstrap 只创建/补齐当前应用 schema 和索引，不执行旧表/旧列 cutover；旧数据清理仍须单独备份、核对和执行。生产环境不得沿用开发凭据或 JWT key，应通过部署环境的安全配置覆盖。

基础 Web/API 启动不依赖外部 MCP stdio 服务；macOS 配置也默认关闭可选客户端，平台自身提供给 Agent 的 MCP 接口不受影响。需要内置 Playwright MCP 客户端时，设置 `SPRING_AI_MCP_CLIENT_ENABLED=true`，使用对应平台配置，并确保本机 `npx` 命令及服务可用。

Windows（PowerShell）：

```powershell
.\mvnw.cmd test
.\mvnw.cmd spring-boot:run
```

macOS / Linux：

```bash
./mvnw test
./mvnw spring-boot:run -Dspring-boot.run.profiles=macos
```

删除或重命名 Java 类后，先用 `./mvnw clean spring-boot:run -Dspring-boot.run.profiles=macos` 启动一次，清除 `target` 中残留的旧类。

`./mvnw test` 包含 Spring 应用上下文集成测试，会连接本地 PostgreSQL 并校验当前 schema。测试 AI/JWT 使用测试值，不需要真实服务商密钥；其它外部集成仍按各自测试说明配置。

服务默认监听 `8080`。启动后可访问 Swagger UI：`http://localhost:8080/swagger-ui.html`；LCD_085 v2 设备 WebSocket：`ws://localhost:8080/ws/sdui/v2`。

## 前端项目

当前管理前端位于 `../sdui-studio-web/`（`/Users/nazaria/Public/src/sdui-studio-web`）。在该目录执行 `pnpm build` 可完成类型检查与构建；页面开发遵循该项目的 `AGENTS.md`。

## 文档

| 文档 | 作用 |
| --- | --- |
| [文档入口](docs/README.md) | 当前模块、专题与终端契约导航。 |
| [项目实现基线](docs/implementation/PROJECT_BASELINE_GUIDE.md) | 系统角色、能力、使用流程与当前边界。 |
| [业务配置](docs/modules/business-configuration/BASELINE.md) | Studio 编辑、工作流 V2、部署和素材准备。 |
| [Agent 接入](docs/modules/agent/BASELINE.md) | MCP 四入口、用户凭据、作品和 Lua 创作。 |
| [终端交互](docs/terminal-interaction/README.md) | 已确认的终端协议与事实素材。 |

## 文档权威性

当前基线核对日期为 2026-11-27，依据工作区源码维护，包含未提交实现。Java 代码、已确认终端契约、前端实际界面与运行中的 OpenAPI 共同用于核对行为。日期目录保留设计与当时验证记录，归档不作为现行行为依据；代码实现、生产发布和真机验收分别判断。

### 业务部署

在业务编辑器选择设备后点击“部署”即可，平台自动保存草稿、校验配置、生成部署版本并同步所需素材，无需单独冻结、检查或手动同步。离线设备上线后自动安装；部分失败可直接重试已有部署。素材准备超过单次等待时间会返回具体原因，后台同步任务继续执行，稍后重试即可。
