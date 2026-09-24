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

**Tests** use JUnit 5 (Jupiter) + Mockito (via `spring-boot-starter-test`). No test database or H2 — `@SpringBootTest` loads the real application context. All 18 test classes are under `src/test/java/com/zwbd/agentnexus/sdui/` (SDUI domain only).

## Architecture Overview

**This is an SDUI (Server-Driven UI) management platform** — the backend serves a Vue3 management console (state machine editor, device manager, debug panel) and communicates with ESP32-class IoT devices over WebSocket. AI/Agent capabilities are auxiliary, supporting the SDUI platform (e.g., TTS/STT for audio, DrawThings for image generation, RAG for knowledge retrieval).

**Stack:** Java 17, Spring Boot 3.5.5, Spring AI 1.0.3, Maven, PostgreSQL 15+ with pgvector. Heavy use of Lombok (`@Data`, `@Slf4j`, `@RequiredArgsConstructor`).

Key dependencies: `spring-boot-starter-websocket`, `spring-boot-starter-security` + jjwt 0.11.5 (JWT auth), `spring-boot-starter-freemarker`, `jackson-dataformat-yaml` (YAML config parsing), `springdoc-openapi` 2.6.0 (Swagger), `spring-boot-starter-actuator` + Micrometer tracing + Zipkin Brave (observability), `spring-boot-devtools`.

Main class: `DbCrawlerV4Application.java` (legacy name from the project's origins as a database crawler). `@EnableAsync` + `CommonConfig.executorService()` provides a fixed thread pool of 10.

### Package Map

| Package | Responsibility |
|---------|---------------|
| `ai` | (Auxiliary) Agent runtime, chat with SSE streaming, model registry, tool management, MCP connections, dynamic LLM provider registration |
| `common` | Shared web config (CORS, GlobalContext ThreadLocal), ApiResponse wrapper, exception handling, JPA converters, FreeMarker config |
| `drawthings` | AI image generation via local DrawThings (Stable Diffusion) server. Conditionally enabled (`drawthings.enabled=true`). Exposes `local:generateImage` as a Spring AI `@Tool`. |
| `sdui` | **Server-Driven UI for IoT devices** — the project's main focus. WebSocket, binary protocol, section orchestration, device management, capability system, event system, node-workflow orchestration. |
| `security` | JWT auth, RBAC (admin/editor/guest), stateless sessions |
| `space` | Multi-tenant business space CRUD (`BusinessSpace` entity, `SpaceRepository`, `SpaceService`, `SpaceController`) |
| `utils` | `MapUtil` (map flattening), `StringListConverter` (JPA `AttributeConverter`), `TemplateRenderService` (FreeMarker-based string template rendering) |

### Key Architectural Patterns

**Sealed Class Hierarchies** — Used for type-safe discriminated unions:
- `SectionData` (sealed interface) permits 12 record subclasses (HeroData, MetricData, ChartData, TimerData, ImageData, ActionData, ProgressData, TextData, OverlayData, ListData, ToggleData, NavData), each mapped to a `SectionType` enum value.
- All use Jackson `@JsonTypeInfo`/`@JsonSubTypes` for polymorphic JSON serialization.

**GlobalContext ThreadLocal** (`common/web/GlobalContext.java`): Request-scoped context holding `space_id`, `user_id`, and `trace_id`. Populated by `GlobalContextInterceptor` from the `X-Space-Id` header. Multi-tenancy uses Hibernate's `@TenantId` + `SpaceIdResolver` to inject the space ID into JPA queries.

**MessageRouter Plugin Pattern** (`sdui/MessageRouter.java`): Incoming WebSocket messages are routed to handler implementations discovered via Spring constructor injection of `List<TopicHandler>` and `List<BinaryFrameHandler>`. Each handler declares its supported topic string or binary msgType int; the router builds a dispatch map at `@PostConstruct` time. Text messages carry a JSON `SduiMessage` envelope (topic + deviceId + payload); binary messages use the custom binary frame protocol.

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

PostgreSQL with `pgvector` extension for vector similarity search. Hibernate `ddl-auto: update` manages schema. The `document_chunks` table uses HNSW index with COSINE_DISTANCE and 1024 dimensions. Chat memory uses JDBC-backed persistence with `initialize-schema: always`. Note: `docs/sql/` is empty and `resources/schema.sql.bak` is a legacy backup (not loaded by Hibernate).

## SDUI Core Architecture

The SDUI (Server-Driven UI) system is the project's primary focus. It enables ESP32-class IoT devices to connect via WebSocket, report capabilities, receive dynamic UI (Section-based screens), and send interaction events back. See `docs/PROJECT_OVERVIEW.md` for the full vision.

### Dual-Channel Protocol (`sdui/protocol/`)

- **JSON Topic channel**: Text WebSocket frames with a `SduiMessage` envelope (topic + deviceId + payload). Used for commands, heartbeat, capability exchange, and device lifecycle.
- **UI3 Binary channel**: Custom binary frame format — header (magic `0x5344`, version, msgType, seq, payloadLen, CRC32) + TLV payload, little-endian byte order. Used for section rendering, audio PCM, and input events.
- `SduiProtocolService` encodes/decodes binary frames; `BinaryProtocolCodec` handles the low-level format.
- `DeviceProtocolCatalog` records protocol decisions per device (capability snapshot, negotiated protocol version).

### Section Type System (`sdui/section/`)

12 section types form the UI vocabulary delivered to devices: Hero, Metric, Chart, Timer, Image, Action, Progress, Text, Overlay, List, Toggle, Nav. Each is a record subclass of the sealed `SectionData` interface.

- `SectionScene` — a full page push (all sections for a page).
- `SectionPatch` — incremental updates (add/update/remove individual sections).
- `SectionTypeCatalog` — static registry of all 12 types with field definitions, interaction events, constraints, and compact-mode field filtering.
- `SectionCapabilityAdapter` — adapts sections to device capabilities (RICH vs COMPACT render modes).

### 业务编排 (`sdui/workflow/` + `sdui/v2/business/`)

The platform currently expresses a "business" as a **node graph**: `NodeWorkflowDefinition` (slots + nodes + edges + uiTemplates). `NodeWorkflowEdge` carries only `from`/`to` with no condition field, and `NodeWorkflowSupport.executionPlan` topologically sorts the reachable subgraph into a **linear plan** — in practice a linear flow with a graph editor.

- Definitions and runtime: `NodeWorkflowService` / `NodeWorkflowManagementService` (CRUD, pre-flight), `NodeWorkflowDeploymentService` (deploy), `NodeWorkflowRuntimeService` (interaction hand-back), `NodeWorkflowRunContextService`.
- Parameter binding: `NodeWorkflowParameterResolver` resolves `{"$ref": nodeId}`, with types declared in `NodeTypeRegistry` (hard-coded node output/param types in Java).
- Compilation to devices: `WorkflowBusinessConfigAssembler` pushes down the static prefix per slot at deploy time, truncates at the first non-sinkable node, and freezes the rest as `platformSteps` in the deployment record; `WorkflowActionMapper` maps node types to v2 actions/messages.
- Runtime hand-back: device `platform.interaction.report(token)` → the token's `contextRef` (`wf:<workflowId>:<triggerNodeId>`) → `WorkflowPlatformStepExecutor`.
- Device-side config model lives in `sdui/v2/business/`: `BusinessConfig{configVersion, triggers[]}` (wire name `business.update`).

> This section describes **current implementation, not the target design**. The target business-construction model, its gap to the terminal's `lcd085.v2` (`business.scenes.replace`), and the confirmed decisions R1–R12 plus the implementation plan live in `docs/sdui/BUSINESS_BUILDING.md`.

### Capability System (`sdui/capability/`)

Defines what IoT devices can do — inputs (buttons, audio, motion), outputs (display, brightness, RGB, audio), commands (with parameter schemas), and display constraints per `size_class`.

- `CapabilityCatalog` — loads preset device capabilities from `capability-catalog.yml` (v2.0 format) at startup.
- `PlatformCapabilityRegistry` — registers server-side capabilities (e.g., `platform.audio.prompt.play` for TTS) with runtime handlers and debug routes.
- `CapabilityContractService` — resolves a device's full capability contract by merging reported capabilities against the catalog.
- `CapabilityInvocationValidator` / `CapabilityValidator` — validates capability invocations (debug and workflow) and state machine deployment definitions.

### Event System (`sdui/event/`)

Configuration-driven event type system loaded from `sdui-event-catalog.yml`.

- `EventDefinition` — canonical event record: `eventId`, `EventKind` (COMMAND/SECTION), `Direction` (INBOUND/OUTBOUND), `EventCategory`, payload schema, constraints.
- `EventRegistry` — in-memory registry with lookup by ID, alias resolution, and validation. Separates command vs. section event domains.
- Section interaction events are dynamically declared per section type (e.g., `action_section` → `action.click`, `toggle_section` → `toggle.change`).

### WebSocket & Device Management

Endpoint: `ws://host:8080/ws/sdui`. `SduiWebSocketHandler` routes text messages by topic and binary messages by msgType via `MessageRouter`. Device sessions tracked in `DeviceSessionManager` (`ConcurrentHashMap<deviceId, WebSocketSession>`).

Key services:
- `DeviceLifecycleService` — device hello/connect, disconnect, heartbeat, timeout detection.
- `ClaimService` — device claiming flow: a device connects unclaimed, an admin assigns it to a space.
- `CommandDispatcher` / `CommandService` — sends `SduiDeviceCommand` to connected devices, tracks delivery with ACK.
- `CommandResultStreamService` — streams command lifecycle results (ACK, timeout, rejection) to listeners (used by the state machine command event bridge).
- `EventStreamService` — SSE streams device events to the frontend management console.

Binary frame handlers implement `BinaryFrameHandler` interface (`AckBinaryHandler`, `ErrorBinaryHandler`, `EventInputHandler`).

### Audio Subsystem (`sdui/service/audio/`)

Provider-based audio pipeline:
- `SttProvider` interface with `FfmpegSttProvider` (whisper) implementation.
- `TtsProvider` interface with `FfmpegTtsProvider` and `MacOsTtsEngine` (macOS `say` command) implementations.
- `AudioRecordHandler` / `AudioRecordChunkHandler` — handle incoming audio recordings and streaming chunks from devices.
- `AudioConversionService` — format conversion (sample rate, codec).

### SDUI Controllers (`sdui/controller/`)

REST APIs under `/api/v1/sdui/` serving the frontend management console:
- `BoardTypeController` — board/device type definitions for the state machine editor.
- `CapabilityController` — device capability information.
- `DebugController` — debug endpoints for testing device commands and section rendering.
- `DeviceController` — device listing, details, status, connection history.
- `EventCatalogController` — event catalog for building state machine transitions.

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
- All SDUI REST endpoints are under `/api/v1/sdui/` (spread across `sdui/controller/` and `sdui/workflow/` controllers)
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
