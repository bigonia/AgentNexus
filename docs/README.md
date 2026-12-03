# AgentNexus 文档入口

[离线录音与公共校时平台接入指导（2026-12-03）](implementation/2026-12-03/OFFLINE_RECORDING_AND_TIME_PLATFORM_GUIDE.md)：双方源码已实现待合并，包含HTTP入口、V57迁移、校时配置、终端契约和验证边界；终端构建及真实联调待完成。

本文是文档体系的统一导航。项目与七个核心模块基线已于 2026-11-27 按当前工作区源码核对，根目录 `readme.md` 同步维护。日期目录保存设计及当时验证记录，可能包含已被替代的入口和限制；当前行为先读基线。

本次核对发现并修正：已落地重构仍标待实施、Agent 场景与整机占用旧语义、旧 Schema 版本、Token 授权及导出说明、素材需手动同步和编辑器自动镜像说明，以及根 README 失效链接。核对范围包含未提交代码，不代表线上已发布或真机已验收。

本次偏差、实现依据和验证范围见[基线核对记录](implementation/2026-11-27/DOCUMENTATION_BASELINE_REVIEW.md)。

当前前端项目为 `../sdui-studio-web/`（`/Users/nazaria/Public/src/sdui-studio-web`），采用 Vue 3、TypeScript 与自建界面组件。前端构建命令为 `pnpm build`。归档中的旧仓库路径仅记录历史实现，不作为当前开发入口。

当前 MCP 接入与评估见 [MCP 接入评估与改造（2026-11-10）](modules/agent/2026-11-10/MCP_ACCESS_REVIEW.md)：四个固定入口、按需契约、Studio 业务及 Lua 页面链路。旧日期接入说明中的工具直接调用方式以此文为准。

Lua 页面平台化创作见 [设计方案](modules/agent/2026-11-26/LUA_AUTHORING_PREVIEW_DESIGN.md)与[实现计划](modules/agent/2026-11-26/LUA_AUTHORING_PREVIEW_PLAN.md)：Agent 获取设备上下文并编写 Lua，平台返回原生预渲染图片和诊断，再复用现有资源与部署链路。首轮代码已实现上下文、原生隔离预览、Studio 页面和预览绑定发布门禁；默认需配置 Worker 镜像才可渲染。容器/真实数据库与线上 MCP、实屏验收待完成，见 [运行说明](../ops/lua-preview/README.md)。

[工作流复用灯光与Canvas作品](modules/agent/2026-11-24/WORKFLOW_CREATION_REUSE.md)说明Agent、工作流V2、Studio及临时互动如何固定引用同一作品。

最新能力分层及作品复用见 [渐进发现、作品复用与灯光控制](modules/agent/2026-11-24/CREATIONS_AND_PROGRESSIVE_DISCOVERY.md)：平台代码已接入，自定义灯光已按终端提供的Schema 10契约接入，终端构建刷机与真机联调待完成。

最新优化见 [真机反馈后的 MCP 优化](modules/agent/2026-11-11/MCP_REFINEMENTS.md)。

- [MCP 首次接入真机联调记录](modules/agent/2026-11-11/MCP_LIVE_TEST.md)：协议实测、缺陷修复、实体按键及部署恢复闭环。

[本地页面规则重构（2026-11-30）](implementation/2026-11-30/LOCAL_PAGE_RULES_REFACTOR.md)：终端已提交推送，平台首轮源码已接入，待真机联调。把页面内容随安装下发、切页在本地完成，平台只负责终端算不出来的部分，并新增字段级增量更新；按额度记账、单链验证、全量预载、额度解耦四阶段推进。

[场景额度记账（2026-11-30）](modules/runtime-scenes/2026-11-30/SCENE_QUOTA_ACCOUNTING.md)：首页双击 A 报「规则组数量 9 超过上限 8」的定位与改法。额度是整机共享 8 格，平台自身占 2 格且校验只预留 1 格，另有 4 个空规则组白占名额；平台记账源码已调整，无绑定页不再占组，并预留2格系统额度；旧部署重装与生产数据清理仍待确认。

[终端内存优化（2026-11-30）](implementation/2026-11-30/TERMINAL_MEMORY_OPTIMIZATION.md)：录音把设备打进重连循环的定位与改法。问题不是总量不够，而是最坏时刻内部最大连续块只有 3.4KB，TLS 一条 4KB 记录要不到连续内存；方案是搬走（默认去 PSRAM）、让出（分配阈值、DMA 预留池、缓存换内存、绘制缓冲）、管住（启动期预算、低水位打点、重操作准入），验收看最坏时刻而非平均值。

[本地执行粒度与资源交互（2026-11-30）](implementation/2026-11-30/LOCAL_EXECUTION_AND_RESOURCES.md)：讨论稿未实施。上报改为绑定收尾不占步、录音改由按键本地开停、跨设备不列为粒度边界；资源统一用内容标识引用并新增"消费资源"步骤，静态为主、动态受限，等待语义与播放裁决固化在终端。

## 整体实现

[统一业务内核实施记录（2026-11-27）](implementation/2026-11-27/UNIFIED_APP_IMPLEMENTATION.md)：首轮已接入统一定义、页面菜单与动作链校验、执行位置候选、按修订保存及 MCP apps 分组；仅草稿阶段，安装运行和旧体系切换尚未完成。

[平台整体功能裁剪记录（2026-11-27）](implementation/2026-11-27/PLATFORM_FEATURE_REDUCTION.md)：持续记录各模块保留、删除和合并方向。当前已讨论 Agent 唯一业务创作、统一编排内核、菜单页面及终端本地下沉；其中「原生 UI 与 Canvas 裁剪」已在平台/终端/前端完成源码级实施（原生模板收敛为文本/指标卡/菜单、删除主题配置、Canvas 仅静态画面），旧内容切换见[切换清单](implementation/2026-11-27/UI_REDUCTION_MIGRATION_LIST.md)。其他模块后续补充。[统一业务内核设计](implementation/2026-11-27/AGENT_BUSINESS_KERNEL_DESIGN.md)保存具体草案与终端源码评估。

[外部调用与部署安装状态修复（2026-11-25）](implementation/2026-11-25/EXTERNAL_INVOCATION_REPAIR.md)：部署安装状态单独展示、原部署重试指导、V2 external 后台应用启用、Studio 外部凭据认证及公网代理模板；代码检查通过，线上发布和真机联调待完成。

[设备命令顺序执行与业务页面模型](implementation/2026-11-24/DEVICE_OPERATION_AND_BUSINESS_MODEL.md)及[重构实施记录（2026-11-25）](implementation/2026-11-25/DEVICE_OPERATION_REFACTOR.md)：已移除 Agent 会话与整机占用，落实录音例外、SD 完整任务队列、工作流排序及临时页面恢复。代码与本地专项验证完成，服务发布、迁移和真机验收待完成。

[Agent 优先的终端互动收敛方案（2026-11-19）](implementation/2026-11-19/AGENT_INTERACTION_PLAN.md)：明确 Agent 操作粒度、本机／对端绑定、接收侧即时交互和最小插入策略；首轮源码与边界见[实施记录](implementation/2026-11-19/IMPLEMENTATION.md)，未部署或真机验收，私有部署后置。

[用户、资源归属与 Agent 接入权限方向](implementation/2026-10-29/USER_RESOURCE_AUTHORIZATION_DIRECTION.md)记录 2026-10-29 的讨论结论：以用户作为资源主体，MCP 使用用户 Token，设备认领后长期归属，离线仍可查询已有信息；Token 撤销不解绑，平台按用户开放部分模块。用户管理、Token 与 MCP 阶段已实现并合并基线；普通用户登录和页面模块开放待实现，产品定位暂不确定。

[项目功能与实现基线](implementation/PROJECT_BASELINE_GUIDE.md)是首次了解项目的入口，自包含地说明角色、能力、交互与使用方式。

[本地软件、手机 APP 与轻量云端接入方向](implementation/2026-10-29/LOCAL_SOFTWARE_APP_DIRECTION.md)记录 2026-10-29 的跨模块讨论：开发重心转向 PC 局域网与 APP 蓝牙本地使用，云端缩减为可选的 Agent 接入和请求转发服务。该文为待实现方向，包含职责边界、可用性约束及待定事项。

[Agent 自动化业务 V2 验证方案](implementation/2026-10-30/AGENT_WORKFLOW_V2_VALIDATION.md)规定独立验证版设计：以完整 JSON 定义单设备／多终端自动化，参考成熟自动化模型收敛触发、动作、条件与数据引用，接入 Agent 创作、校验和运行。Mermaid 仅作为可选生成展示，V2 独立于旧业务编辑模块。验证版代码已实现，数据库迁移及真机待验证；使用方式见[业务 V2 接入说明](modules/business-configuration/2026-10-30/WORKFLOW_V2_ACCESS.md)。

[菜单播放器升级](modules/agent/2026-10-30/MENU_PLAYER.md)说明通用菜单选择、选曲、切歌、停止及返回列表的实现与验收边界。

[Agent MCP 当前能力与交互边界](modules/agent/2026-10-30/MCP_CAPABILITIES.md)说明统一入口、场景操作、自动化生命周期、素材准备、事件回执与结果语义。

## 核心模块实现基线

每个模块一个目录，`BASELINE.md` 维护当前实现行为，`YYYY-MM-DD/` 日期子目录维护升级讨论。项目整体及跨模块讨论放在 `implementation/YYYY-MM-DD/`。同一主题持续维护原日期目录内的文件，落地后合并到实现基线。确认的目标要标明待实现，不用讨论记录替代现状基线。

| 模块 | 当前实现 | 升级讨论 |
| --- | --- | --- |
| 设备接入与能力 | [基线](modules/device-capabilities/BASELINE.md) | [讨论](modules/device-capabilities/2026-10-15/DISCUSSIONS.md) |
| 显示、音频与能力包装 | [基线](modules/display-audio/BASELINE.md) | [讨论](modules/display-audio/2026-10-15/DISCUSSIONS.md) |
| 业务配置 | [基线及编辑器操作地图](modules/business-configuration/BASELINE.md) | [讨论](modules/business-configuration/2026-10-15/DISCUSSIONS.md) |
| 部署运行与场景管理 | [基线](modules/runtime-scenes/BASELINE.md) | [讨论](modules/runtime-scenes/2026-10-15/DISCUSSIONS.md) |
| SD 资源管理 | [基线](modules/sd-resources/BASELINE.md) | [讨论](modules/sd-resources/2026-10-15/DISCUSSIONS.md) |
| Agent 与外部接入 | [基线](modules/agent/BASELINE.md) | [讨论](modules/agent/2026-10-15/DISCUSSIONS.md)、[展示与通知接入方向](modules/agent/2026-10-26/AGENT_PRESENTATION_DIRECTION.md) |
| 功能调试 | [基线](modules/debugging/BASELINE.md) | [讨论](modules/debugging/2026-10-15/DISCUSSIONS.md) |

前端操作属于对应功能模块，不再建立一套独立前端业务基线。业务运行共享资源归业务配置模块，SD 素材库归 SD 资源模块。

[Agent 展示与通知接入开发方向](modules/agent/2026-10-26/AGENT_PRESENTATION_DIRECTION.md)记录 2026-10-26 的讨论结论：按设备、展示、通知、素材组织能力，隐藏内部管理流程；业务编辑与部署冻结并另行讨论。其中基础展示、通知与素材封装已有代码路径，真实设备效果仍需验证；当前入口和边界见 Agent MCP 能力说明。

Agent 新增能力见 [业务创作接入说明](modules/agent/2026-10-16/AUTHORING_ACCESS.md)：包含授权、HTTP/MCP 工具、候选校验与保存示例。后续 [资源准备与部署接入说明](modules/agent/2026-10-16/DEPLOYMENT_ACCESS.md)覆盖独立部署授权、同步与对账、部署请求幂等及结果查询。

[临时素材消费与编辑器助手](modules/agent/2026-10-16/MATERIALS_AND_EDITOR_ASSISTANT.md)说明已有素材的显示/播放、会话内播放控制，以及编辑器中生成、校验和应用候选草稿的流程。

## 终端交互定义

[终端交互目录](terminal-interaction/README.md)独立维护终端通信模型、核心协议与事实素材。协议文档独立于平台实现基线维护。协议事实变化需有终端交付或实际能力证据，不随平台方案推导修改。

平台如何适配、组合和使用协议，由各模块基线说明；尚未确认的固件补充不是终端事实。

## 历史归档

[归档说明](archive/README.md)与[迁移清单](archive/MIGRATION_MAP.md)收纳旧模型、提案、分轮需求、实施计划、验收记录及前端讨论，留待后续删除。历史资料保留供追溯。

归档不作为现行设计或开发授权。当前基线不依赖归档才能理解，之后删除归档不会损失当前模块功能说明。

- [应用输入与外部交互、按键模拟待终端事项](modules/agent/2026-10-30/APPLICATION_INTERACTIONS.md)

- [自定义处理任务、主动连接执行端与工作流续接](modules/agent/2026-10-30/PROCESSING_TASKS.md)

按钮显示名称统一为 A（plus）、B（pwr）、C（boot），MCP 已同步名称及原始事件映射；参见[按钮输入契约](modules/agent/2026-10-30/APPLICATION_INTERACTIONS.md#输入发现与按键模拟)。协议事件标识保持终端原值。
