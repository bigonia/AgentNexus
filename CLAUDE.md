# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Build / Run / Test

```bash
# Build (skip tests)
mvnw clean package -DskipTests

# Run tests
mvnw test

# Run a single test class
mvnw test -Dtest=ClassName

# Run a single test method
mvnw test -Dtest=ClassName#methodName

# Run the app (macOS: use the macos profile for correct MCP stdio commands)
mvnw spring-boot:run -Dspring-boot.run.profiles=macos
# Or after packaging:
java -jar target/AgentNexus-0.0.1-SNAPSHOT.jar --spring.profiles.active=macos
```

The app starts on port **8080**. Swagger UI at `http://localhost:8080/swagger-ui.html`. API base path is `/api/v1/` (not all controllers follow this).

**macOS profile** (`application-macos.yml`): Overrides the MCP Playwright stdio command from Windows `cmd /c npx` to `zsh -c npx`. Always use `-Dspring-boot.run.profiles=macos` on macOS.

**Tests** use JUnit 5 (Jupiter) + Mockito (via `spring-boot-starter-test`). Tests mirror production packages under `src/test/java/`; `@SpringBootTest` loads the real application context and may require configured external services.

## Architecture Overview

**This is an SDUI (Server-Driven UI) device platform** — it communicates with terminals over the v2 WebSocket protocol and exposes REST/SSE management and debug APIs. No separate Vue frontend project is included in this repository. AI/Agent capabilities are auxiliary, supporting the SDUI platform (e.g., TTS/STT for audio, DrawThings for image generation, RAG for knowledge retrieval).

**Stack:** Java 17, Spring Boot 3.5.5, Spring AI 1.0.3, Maven, PostgreSQL 15+ with pgvector. Heavy use of Lombok (`@Data`, `@Slf4j`, `@RequiredArgsConstructor`).

Key dependencies: `spring-boot-starter-websocket`, `spring-boot-starter-security` + jjwt 0.11.5 (JWT auth), `spring-boot-starter-freemarker`, `jackson-dataformat-yaml` (YAML config parsing), `springdoc-openapi` 2.6.0 (Swagger), `spring-boot-starter-actuator` + Micrometer tracing + Zipkin Brave (observability), `spring-boot-devtools`.

Main class: `DbCrawlerV4Application.java` (legacy name from the project's origins as a database crawler). `@EnableAsync` + `CommonConfig.executorService()` provides a fixed thread pool of 10.

### Package Map

| Package | Responsibility |
|---------|---------------|
| `ai` | (Auxiliary) Agent runtime, chat with SSE streaming, model registry, tool management, MCP connections, dynamic LLM provider registration |
| `common` | Shared web config (CORS, GlobalContext ThreadLocal), ApiResponse wrapper, exception handling, JPA converters, FreeMarker config |
| `drawthings` | AI image generation via local DrawThings (Stable Diffusion) server. Conditionally enabled (`drawthings.enabled=true`). Exposes `local:generateImage` as a Spring AI `@Tool`. |
| `sdui` | **Server-Driven UI for IoT devices** — v2 protocol, device management, capability, display, audio, and the single business-flow model under `orchestration/`. |
| `security` | JWT auth, RBAC (admin/editor/guest), stateless sessions |
| `space` | Multi-tenant business space CRUD (`BusinessSpace` entity, `SpaceRepository`, `SpaceService`, `SpaceController`) |
| `utils` | `MapUtil` (map flattening), `StringListConverter` (JPA `AttributeConverter`), `TemplateRenderService` (FreeMarker-based string template rendering) |

### Key Architectural Patterns

The active SDUI architecture and module boundaries are documented in `docs/PROJECT_OVERVIEW.md` and `docs/sdui/PLATFORM_REFACTOR.md`. Do not use the archived pre-consolidation designs as implementation guidance.

**GlobalContext ThreadLocal** (`common/web/GlobalContext.java`): request-scoped context for authenticated user/tenant and trace data. Follow current entity and service mappings; do not assume old SDUI `space_id` columns remain part of the active model.

**Tool Provider Namespacing** (`ai/tools/GlobalToolManager.java`): Tools registered as `providerId:toolName` (e.g., `local:getCurrentDateTime`, `mcp-playwright:navigate`, `local:generateImage`). Supports local `@Tool`-annotated methods and MCP tools.

**Dynamic AI Provider Registration** (`ai/config/DynamicAiProviderRegistrar.java`): Registers multiple LLM providers (OpenAI-compatible) at runtime from `DynamicAiProvidersProperties`. Enables switching models without restart.

### API Response Convention

All controllers return `ApiResponse<T>` (code `20000` = success). The `GlobalResponseAdvice` (`@RestControllerAdvice`) handles `MethodArgumentNotValidException` and `CommonException` globally. Validation uses `jakarta.validation` annotations on request DTOs.

### JWT Auth Flow

1. `POST /api/auth/login` returns a JWT token
2. `JwtRequestFilter` extracts Bearer token from `Authorization` header, validates, sets `SecurityContext`
3. In-memory users: admin (`ROLE_admin`), editor (`ROLE_editor`), guest (`ROLE_sdui_only`)
4. JWT secret and expiration configured via `jwt.secret` / `jwt.expiration` in application.yml
5. All `/api/**`, `/ws/**`, `/` paths are permitted (auth checks are role-based within endpoints)

### Database

PostgreSQL with the `pgvector` extension. Schema changes are managed by Flyway under `src/main/resources/db/migration/`; migrations are disabled by default and require an explicitly verified target plus backup before setting `DB_MIGRATIONS_ENABLED=true`. Existing non-empty databases baseline at version 0 before versioned migrations. Hibernate uses `ddl-auto: validate`; SQL init, Spring AI JDBC chat-memory DDL, and pgvector-store DDL are disabled at startup. V1 creates the current mappings, including `document_chunks` with an HNSW index, `COSINE_DISTANCE`, and 1024 dimensions. Do not describe Hibernate or Spring AI as schema owners, and do not run migrations against a shared database without explicit authorization.

## SDUI Core Architecture

The active platform connects terminals through **`/ws/sdui/v2` only**. The v2 protocol, capabilities, display, audio, session and device transport live under `sdui/v2/`; device persistence, claiming and telemetry administration live under `sdui/device/`; business authoring, validation, compilation, deployment and runtime continuation live under `sdui/orchestration/`. See `docs/PROJECT_OVERVIEW.md`, `docs/sdui/PLATFORM_REFACTOR.md`, and `docs/sdui/DELIVERY_CHECKLIST.md` for maintained boundaries and status.

- **Protocol:** `v2/protocol/` owns JSON envelopes and the v2 binary framing; `v2/transport/` owns the WebSocket, request routing, device execution lane and event sinks. There is no legacy `MessageRouter` or `/ws/sdui` channel.
- **Capabilities:** `v2/capability/` stores and projects terminal-reported `CapabilitySchemaV2`; platform action contracts are maintained separately in `orchestration/contract/` and validation. Device schema is authoritative for device-specific usability.
- **Display:** `v2/display/` owns the current view and Section projection. `V2SectionCatalog` defines editor template metadata; device schema gates which templates can be used. Legacy Page/Section scene/patch codecs and `sdui-event-catalog.yml` are removed.
- **Business flow:** `orchestration/model/` is the single ordered flow model (`BusinessDefinition`, `Flow`, steps and `@name` value references). `orchestration/compile/` freezes device and platform steps; `orchestration/deploy/` persists the deployed snapshot; `orchestration/runtime/FlowRuntimeService` resumes by the report token's exact deployment and flow identity. Do not reintroduce node-graph or `contextRef` compatibility models.
- **Audio:** `v2/audio/` and `v2/transport/sink/` own v2 audio lifecycle, uplink capture, platform STT/TTS providers and conversion implementations.
- **Management APIs:** controllers under `sdui/controller/` expose device/capability/catalog/editor/business/debug/artifact APIs. `docs/API_REFERENCE.md` lists active groups; Swagger is the field-level contract.

### DrawThings Image Generation

Calls a local DrawThings (Stable Diffusion) server at `http://127.0.0.1:7860` by default via the Automatic1111-compatible `/sdapi/v1/txt2img` endpoint.

## AI Agent Platform (`ai/`) — Auxiliary

AI capabilities are **auxiliary** to the SDUI platform. Used primarily for TTS/STT in audio pipelines, image generation for device display, and optional RAG-powered chat.

| Sub-package | Purpose |
|-------------|---------|
| `ai/config/` | `DynamicAiProviderRegistrar` for runtime LLM registration, `ChatClientConfig` |
| `ai/entity/` | `AgentEntity`, `Conversation`, `McpConnectionEntity` (JPA entities, `@TenantId` on all) |
| `ai/service/` | `AgentChatService` (SSE streaming), `AgentFactory`, `ChatClientService`, `ConversationService`, `McpConnectionService`, `ModelRegistry` |
| `ai/tools/` | `GlobalToolManager` (namespaced tool registry), `CommonTools` (datetime, calculator) |
| `ai/web/controller/` | REST controllers for Agent CRUD, chat (SSE), conversation, MCP connection management |

MCP supports both STDIO and SSE transport types via `spring-ai-starter-mcp-client-webflux`.

## Frontend Project

The management console is a **separate project** (Vue3 + vue-flow) not in this repository. During development it typically runs on **port 8001** and proxies API requests to this backend on port 8080.

The current SDUI management and debug boundary is summarized in
`docs/sdui/PLATFORM_REFACTOR.md`; endpoint details come from Swagger and the controllers.

When debugging frontend-reported issues:
- The frontend sends requests with `Origin: http://localhost:8001` and `X-Space-Id` header for multi-tenant isolation
- CORS is configured in `common/web/WebConfig.java` allowing all origins for `/api/**`
- The `GlobalContextInterceptor` extracts `X-Space-Id` into the ThreadLocal context; missing header defaults to `"default"`
- SDUI REST endpoints are under `/api/v1/sdui/`, primarily in `sdui/controller/`; business-flow APIs are backed by `sdui/orchestration/` services
- Use the curl commands from the frontend's actual requests (Origin + X-Space-Id + Authorization headers) to reproduce issues on the backend side

## Documentation

- `docs/PROJECT_OVERVIEW.md` — current project overview (SDUI Terminal Platform focus)
- `docs/sdui/README.md` — the only entry point for active SDUI documentation (5 active docs + material/history)
- `docs/sdui/PLATFORM_REFACTOR.md` — target architecture, boundaries, and migration order
- `docs/sdui/TERMINAL_CONTRACT.md` — v2 wire contract, conflicts C1–C4 and missing inputs M1–M3
- `docs/sdui/BUSINESS_BUILDING.md` — business-construction (workflow/business-flow) model, confirmed decisions R1–R12, implementation plan (§6)
- `docs/sdui/DELIVERY_CHECKLIST.md` — implementation status, remaining work, and acceptance gates
- `docs/sdui/terminal/` — terminal-authored v2 access guide and simulator scripts (wire facts, do not edit)
- `docs/sdui/proposals/` — undecided design inputs (no contractual force)
- `docs/API_REFERENCE.md` — HTTP API grouping and Swagger usage

## 需求讨论方式（与需求方协作，务必遵守）

SDUI 业务模型的讨论按以下方式推进。**新会话先读这一节，再读 `docs/sdui/`**——
会话内的记忆不跨会话，只有仓库里的文档是长期记忆，所以结论必须落文档。

1. **业务语言优先**：先说业务怎么用，再说配置怎么写；不主动引入实现细节（类、字段、线程、错误码）。
2. **先骨架后展开**：一次只推进一步；先给结构和页面/交互形态，需求方点头再往下拆。
3. **逐项接住**：需求方提出的每一点都编号回应，不合并、不遗漏、不挑着答。
4. **不脑补**：没定下来的不写进文档；未实现的不描述成现状（标注"方向，非现状"）。
5. **被否定的说法留档**：写进 `docs/sdui/BUSINESS_MODEL.md` §12，避免反复讨论同一件事。
6. **每轮结论立即落文档并提交**：中文祈使句提交信息，如 `docs(sdui): ...`。
7. **判断归属**：出现新东西先问"这是用户配的，还是平台功能"——**配置要薄，能兜底的都兜底**。
8. **粒度以用户操作与交互为准**，不以模块或类为准；说清"在哪个区域、做什么、做完什么结果"。
9. **协议事实以 `docs/sdui/terminal/` 为准**（只读，不修改）；涉及终端能力/限制先查证再回答。
10. **AI 交互面不是新设计**：它是把平台已有的功能**切分包装**给 AI 操作，
    **交互逻辑必须与平台一致**。设计 AI 侧之前**先回查平台侧已定的流程与结论**；
    **已定结论不得重新当成开放问题去问**（例如目标的填充方式、单播/广播、逐台结果、部署语义）。
11. **多说人话**：用**叙述**把整件事讲顺——这里配的是什么、按下之后发生什么、为什么是这样。
    需求方要的是**整体逻辑**，不是条件清单；**不要用表格、逐条反驳、"你这里不对"的结构**
    代替解释，纠错也要顺着讲清来龙去脉。第 3 条"逐项接住"指**内容不漏**，不是把每点排成条目。
    只有需求方明确要对照或清单时才用表。
