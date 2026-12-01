# 本地执行粒度与资源交互设计

日期：2026-11-30。状态：**平台已实现静态消费与绑定收尾上报，联机端到端未验证**。对象：一次交互里终端能连续执行到哪、以及工作流如何引用并在本地消费设备上已有的内容。
本文记录页面预载、本地切页与增量更新之后的设计与本轮平台实现；已实现部分见[本地页面规则重构](LOCAL_PAGE_RULES_REFACTOR.md)，两者不合并维护。另见[终端内存优化](TERMINAL_MEMORY_OPTIMIZATION.md)。

## 一、执行粒度

粒度的单位是一次交互，即一个触发对应的一条有序动作序列。终端能执行的是序列开头连续的一段，遇到必须由平台处理的地方交给平台，平台接着跑剩下的步骤。

本地前缀最多四条业务动作；续接不预留动作槽。第五条及首次平台/跨设备步骤之后的步骤按原序留平台。

**上报不再占步。** 上报改为绑定上的收尾属性，由终端在执行完整条本地序列后自动上报一次，需要续接的交互也能用满四步业务动作。终端要保证"恰好上报一次"，不能出现显式步骤和自动收尾两条来源；这一条与运行侧的幂等一起定。

**录音按形态分开。** toggle 可下沉为本地开停，开始事件携带业务标识 context，平台按上下文归档。timed 继续由平台发起、定时停止并等待产物；home_demo 的录音回放与录音转写依赖这条路径，本轮不删除、不改语义。未被认领的采集由平台设一个最长时长兜底，到点强制停止并告知，这是异常处理，不展开设计。

跨设备步骤不作为粒度的边界类型讨论。它的本质是一次平台请求，由平台完成中继与业务包装，与"本地能连续执行几步"是两个维度。

## 二、本地资源交互

### 资源怎么标识

图片、音频、灯效序列、Canvas 帧统一按"一份内容"处理，在业务里用内容标识引用，不引入别名、编号或名称。这样引用与内容一一对应，不会出现同名不同物或同名不同版本。灯效与 Canvas 因此不需要单独设计引用方式。

### 绑定怎么引用

新增一个本地步骤"消费资源"，参数是内容标识加可选参数：音量、是否循环、显示在哪个页面、是否等待完成。终端按资源自身的类型分派——图片解码显示、音频播放、灯效点灯——业务侧不需要为每类资源记一套动作名。它在语义上替代"显示资源""播放资源""灯效序列""Canvas 播放"这些分散入口。

### 静态为主，动态受限

默认静态：绑定里写死一个内容标识，部署时校验该资源必须在机上且内容一致，运行时只按这个标识消费，不查找、不下载、不回落。固定提示音、固定图片、固定灯效、固定动画都属于这一类。

动态是受限扩展，只用于"内容随设备变化"的场景，例如播放设备上已有的某类素材。它必须满足三条：只能按类别、标签或序位选择，不能写表达式；可选清单的顺序必须稳定可复现；消费后必须上报实际使用的标识，平台据此留痕。

### 等待语义

不需要把播放和显示改成同步实现，只需要在绑定层面声明是否等待：默认等待，步骤等到完成或超时才继续，因此"播完提示音再切页"成立；后台播放显式声明不等待，后续步骤立即执行。等待只阻塞这一条绑定序列，不阻塞其它按键和平台命令。

### 播放归终端裁决

固化四条规则：同一时刻只允许一路前台播放，新的前台播放替换旧的；录音独占，录音期间拒绝播放、播放期间拒绝开始录音；停止命令可以打断正在播放的内容；切页、熄灯、切应用不停止播放。平台不再参与裁决，只在每次播放状态变化时收一条状态，记录用、不决策。

### 失败处理

部署期拦截：引用的资源不在机上或内容不匹配，拒绝安装并指出是哪一步。运行期意外（文件损坏、卡被拔）让该步骤失败，序列按既有规则停止并上报，平台把这条标记为可重装，不静默跳过。

### 落地顺序

先只做静态：一条绑定引用一个内容标识，默认等待完成，图片、音频、灯效三类都能消费。动态引用等静态稳定后再加，因为它额外依赖清单位次与结果上报。

## 三、待定

动态资源选择、超过四步的内存预算和真实设备故障验证留待后续。本轮不实现动态下沉。


## 四、2026-11-30 平台实现与契约

协议为 Command Schema **13** / UI Schema **8**。`TerminalSchemaVersions` 是版本唯一常量；能力仍从协商结果投影，不假设设备支持所有动作。

- `SceneCompiler`：本机连续前缀内，固定素材库内容输入（`ValueArgument.Catalog`）已有部署冻结 sha256，且设备允许绑定 `resource.consume` 时，将素材播放/显示编译为该本地动作。参数为 `sha256`、默认 `wait:true`，可指定 `volume`、`loop`、`wait`、`page_id`。运行期引用、未冻结素材、跨设备及平台边界之后均不下沉。当前素材冻结入口支持音频、图片；作品灯效/Canvas 的既有 creationId 平台路径保留，未声称已转换成 SDR 内容消费。
- `SceneDraft` / `ScenePlanCodec`：保存绑定 `report_after`，不再生成隐藏 emit；本地响应另存资源依赖信息，不把库 ID/元数据发给终端。`BusinessMaterialService.dependencies` 同时遍历本地响应与平台步骤，供安装准备与就绪检查使用，重连仍使用冻结内容。
- `TriggerBinding` / `BusinessConfigService` / `V2DeploymentRuntimeAdapter`：准备阶段按部署/环节签发 REPORT token；wire 为 `report_after:true` 和 `report_token`，与触发 token 独立。完整快照保存并恢复同一上报 token，卸载/替换时参与 token 清理。纯平台绑定允许空 `steps` 加收尾上报；纯本地闭环无自动续接。
- `BusinessConfigValidator`：同绑定显式 `business.interaction` emit 与 `report_after` 互斥；收尾 token 必须为1～95 UTF-8字节，业务序列硬上限四步。冻结绑定构造也拒绝互斥与超限。显式 emit 只保留给未使用 report_after 的独立调用路径/旧快照读取，不会与新编译路径同时产生。
- toggle `audio.record`（含省略 mode 的默认 toggle）映射为 `audio.capture.toggle`；可通过固定 `operation:start|toggle|stop` 选择本地开停命令，携带业务 ID `context`。`AudioLifecycleEventSink` 将 context 交给 `UplinkAudioCapture` 归档，timed 已预登记的采集会话优先。`PlatformStepExecutor` 的 timed 分支未修改。

本轮仅验证平台源码、编译与定向测试；终端完成等待、播放互斥裁决、拔卡/损坏恢复和真实设备端到端均未在此仓库验证。用户提供终端源码已审查的前提，不等同于本轮联机验证。

### 本轮验证记录

- `./mvnw -q -DskipTests compile`：通过。
- 定向测试集合：`LocalExecutionCompilerTest,SceneCompilerInitialFlowTest,ScenePlanCodecTest,LocalPageProtocolTest,LocalPageNavigationTest,TerminalSchemaProjectionTest,BusinessConfigValidatorTest,BusinessMaterialServiceTest,DeploymentMaterialPreparationServiceTest,UplinkAudioCaptureTest`，67 条中65条通过、2条断言失败，无执行错误。本轮新增的6条编译/协议用例全部通过。
- 保留的失败：`SceneCompilerInitialFlowTest.menuConfirmationRunsEveryActionOnPlatformAndPreservesFrozenBinding` 仍期望菜单所有动作在平台，实际本地前缀包含 feedback.rgb.off；`BusinessConfigValidatorTest.wireBodyMatchesTerminalVocabulary` 仍期望顶层只有 scenes，实际页面包包含 revision/pages/scenes。未修改这两条断言掩盖失败，因此本轮不能报告专项全部通过。
- 追加执行 `UplinkAudioCaptureTest`（6条）与 `PlatformStepExecutorTest#recordsAudioAsOneBusinessStepAndPublishesItsOutput`（1条）：全部通过；覆盖本地 context 归档、timed 预登记会话优先，以及 timed 发起/停止/产物发布路径。
- 本机 Mockito 默认自附加 JVM 失败；测试重跑使用启动时 agent 参数：`-DargLine=-javaagent:$HOME/.m2/repository/org/mockito/mockito-core/5.17.0/mockito-core-5.17.0.jar`。未更换 mock maker、跳过用例或放宽断言。
- 编译器原先“预留上报槽位”和“纯平台绑定含显式上报步骤”两条测试已按本轮要求重写，分别验证四步业务前缀+第五步平台续接，以及空业务序列+绑定收尾上报。这是新契约覆盖，不是保留旧语义后修改预期。

### 旧契约用例更新后的重跑

用户已明确上述两条失败属于旧契约断言。仅更新这两条用例，不修改产品代码、不删除用例：菜单用例改名为 `menuConfirmationSinksLocalPrefixAndReportsAfterForPlatformContinuation`，验证 rgb.off 本地下沉、ui.show 平台续接、report_after 以及冻结往返；wire 用例加入预载页与初始页，验证顶层 revision/pages/initial_page_id/scenes，并保留原有绑定与步骤字段校验。

使用上述启动时 Mockito agent 参数重跑同一组10个测试类：**68条全部通过，失败0、错误0、跳过0**。数量比此前67条增加1，是上一轮追加的本地录音context/timed会话身份用例现已包含在整组重跑中，本轮未新增其他用例。此前失败记录为历史结果，不代表本次重跑结果。真实终端联机、等待/播放裁决和存储故障场景仍未覆盖；本轮未执行全量测试。

## 灯效资源的平台侧补齐（2026-11-30）

终端已具备 `rgb_sequence` 资源类型（编号 6）与本地消费，平台侧本轮补齐生产端，使"绑定静态引用灯效、终端本地播放"端到端成立。

新增 `SdrResourceCodec.Type.RGB_SEQUENCE` 与 `encodeRgbSequence`：头偏移 12 帧数、14 像素数、15 亮度、16 repeat、18 end_action，每帧为 `duration_ms`(uint32 LE) + RGB888；限制 1～64 帧、1～8 像素、每帧 20～60000 毫秒。校验按同一布局反验，头部声明与载荷不一致时报错。

新增 `LightSequenceResourceService`：冻结阶段把固定引用的灯效作品（`creationId` 字面量）编码成 `rgb_sequence` 资源，按内容 sha256 去重登记，并在步骤上补一个 `resource` 参数（与素材的 Catalog 语义一致）。**`creationId` 保留不删**，设备不支持本地消费时仍走平台播放序列，两条路径共享同一内容身份。

编译侧：`resource` 参数命中已有的 Catalog 下沉分支，编成 `resource.consume`；`repeat=0` 映射为 `loop=true`，循环次数与亮度已编进资源头。`CapabilityPackaging` 对带素材输入的灯效放行，避免被包装能力校验误拒。

验证：`./mvnw -q -DskipTests compile` 通过；定向 11 个测试类共 73 条全部通过，含新增的 `SdrResourceCodecRgbSequenceTest`（3 条）与 `LocalExecutionCompilerTest` 中的两条灯效用例（冻结资源下沉、未折叠时留平台）。未做真机与真实平台联调。

仍未做：动态资源引用（按本方案分阶段保留在平台侧）。
