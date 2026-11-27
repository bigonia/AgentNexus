# MCP 测试反馈分析与修复

基于 `docs/tmp/debug.md` 对照当前实现。以下“已修改”表示源码完成，不表示在线服务已部署或物理终端已验收。

## 已修改

| 反馈 | 定位与处理 |
| --- | --- |
| 展示 `scene_not_found` | 日志确认目标为 `nexus-agent`。持久化 settings.enabled 不证明终端规则已安装；新建展示会话前重新确认完整规则投影安装，安装失败则停止，不继续发送依赖该规则的显示。未确认固件缺模块；仍需真机复测。 |
| 按键启用 `config_invalid` | 工作流直接构造的 ResponseStep 使用错误名称 `platform.interaction.report`，序列化为 command；改用协议常量 `business.interaction`，序列化为 emit。启用/页面失败保留原错误码。 |
| 错误位置不一 | 异步操作保留详细 result，同时把失败的 error/reason 提到外层；组合通道失败提供 operation_failed，逐通道原始结果仍在 result。 |
| 校验仅报首错、阈值不明 | 普通工具参数递归汇总缺参、未知参数和字段问题；数组带下标；上下界提示带具体数值。语义互斥等业务检查仍按执行顺序返回。 |
| 播放查询滞后 | 本调用方仍占有当前连接音频时，get_playback 主动查询终端并更新播放记录与占用；返回 statusConfirmed、terminalState 或 statusError，查询失败不释放保护。 |
| 无人声转写失败 | STT 提供方正常返回空结果时，ai.stt 成功产出空字符串，detail.recognized=false；引擎未配置/异常仍失败。可用 if 与空字符串比较。 |
| 字符串引用静默失效 | review 拒绝包含 input./steps./event. 引用占位符的隐式插值，提示改用完整 ref；literal 包装明确表示原样文本。普通输入数据不作表达式求值。 |
| 不存在素材仍校验成功 | 对 action.with.resourceId 的静态字符串及 literal 字符串检查当前账号素材存在性和图片/音频类型；动态 ref 仍需运行时检查。素材准备就绪不作静态保证。 |
| 复合条件提示误导 | 条件对象被放入比较操作数时明确提示不支持，并建议嵌套 if。 |
| 板型为空 | 返回 boardKnown 和未声明板型说明，不猜测机型；board 仍以终端能力为准。 |

## 核查后保留的架构与能力边界

- upload_file 是账号级临时文件入口，不接受 deviceId；文件稍后可用于多设备。不为参数一致性引入虚假的设备归属。
- requestId 保护耗时/设备动作不重复执行；文件上传生成临时句柄，语义不同。暂不强制所有工具采用同样字段。
- MCP 原始文件上限 256 KiB = 262144 字节；base64 最大长度 349528 字符，二者不是矛盾。HTTP multipart 上限16 MiB；当前 JwtRequestFilter 允许 `/api/v1/sdui/agent/files`。反馈中的 scope 错误需复核实际服务版本、URL 和凭据，不扩大 Token 权限。
- 菜单限制已由后续播放器升级替代：工作流新增 menu_select 入口，普通 show_content 仍不创建交互处理器。详见 [菜单播放器升级](MENU_PLAYER.md)。
- 灯光通知自动清理；工作流已有 light.set 和独立 light.off，反馈中的“无独立关灯”不符合当前动作目录。
- 当前保留音频及业务占用保护；后续播放器升级仅开放当前调用方的素材切歌、停止和返回菜单。播放中灯光联动仍不承诺。
- 不以文件字节量推断压缩后音频时长；MP3 转 PCM、图片转换为终端格式后体积变化属于格式转换。图片限制以目标终端能力与资源格式为准，不能凭平台改大数值突破固件缓冲区。
- 暂停/断点续播需要终端位置与恢复协议；当前只有停止，不伪装为暂停。定时调度、循环、复合布尔表达式、扩大步骤预算属于新能力，不在本次纠错中隐式加入。
- 工作流定义/运行/事件持久化；普通操作记录仍是进程内24小时。持久化普通操作需设计重启后 unknown 和幂等恢复语义，本次未改为数据库日志。
- 列表字段命名与跨域时间字段尚未统一。统一时间需结合存量 LocalDateTime 的数据库时区与写入来源迁移，不能直接附加 UTC 后缀冒充已知时区。

## 验证与待验收

- `./mvnw -q -DskipTests compile`：通过。
- `./mvnw -q -Dtest=AgentMaterialPlaybackServiceTest test`：被现存测试源码编译错误阻断（AgentDeploymentServiceTest、ClaimServiceTest、TerminalSceneRuntimeTest 等旧构造器/接口），未进入测试执行。
- JShell 检查：缺参及未知参数汇总、business.interaction 序列化为 emit，均通过。
- 后续使用用户提供的 MCP 连接完成在线验收；凭据仅用于内存中的认证请求，未保存。当前开发服务会在编译时自动热重载并触发终端重连，未刷写固件。
- 真机验收需连接具备普通设备、工作流编辑和执行权限的 MCP：先核对部署版本；依次验证四类显示、按键启用与事件回执、音频播放后状态查询及停止；再验证 HTTP 文件上传与空白录音分支。物理屏幕与声音效果仍需观察终端。

## 在线验收补充（2026-10-30）

使用账号所属在线终端完成以下验证，不把终端回执扩大解释为人工物理观察：

- 文字显示、status_section 模板、Canvas 单帧：succeeded / terminal_acknowledged。
- BOOT 短按规则：enabled=true、triggerPageActive=true；收到一条 accepted 真实事件，关联运行 f789477a-e263-42aa-9737-146042e5a804 为 succeeded，audio.tone 步骤成功。
- 图片：首次发现 SD 状态记录并发写入的乐观锁冲突。修复后重测 succeeded / displayed。
- 本地短音频：播放请求受理，随后 get_playback 为 succeeded、ownsAudio=false。
- HTTP multipart：普通文件和 300 KiB 文件均 HTTP200，确认超过 MCP 小文件上限的 HTTP 通道可用。临时测试上传不入素材库，按30分钟TTL过期。
- workflow_review：同一次请求同时返回不存在的素材与隐式插值问题；未保存负面测试定义。

新增修复：SD 状态、完整清单和失效标记的写入，在事务内锁定带归属条件的稳定设备行，覆盖首次建记录的竞争。生命周期监听移至独立组件，在进入设备归属范围后经服务代理开启事务，避免自调用绕过事务。状态上报增加连接代际检查。数据库异常映射为稳定存储错误，持久化错误说明限长，避免再次触发 varchar(256) 写入失败。

最终编译后的追加验收：

- 组合通知 display + 本地长音频：两通道成功。播放中 get_playback 返回 statusConfirmed=true、terminalState=playing、state=running、ownsAudio=true；stop_playback 得到 stopped，随后 ownsAudio=false、state=cancelled、error=stopped_by_user。
- 四个并发素材准备请求（图片/音频混合）全部 succeeded / ready；最终服务启动后的日志未出现新的乐观锁冲突、错误字段超长或 ERROR 行。此为有限并发验证，不代表长期负载测试。
- 已清除本次展示，按键测试规则处于 disabled，音频已停止；未修改原有工作流定义或删除用户素材。
- 各测试完成于23:15前后（Asia/Shanghai）。物理像素与扬声器听感未作人工验收；无人声语音识别未作真机验收。


## 2026-10-31：应用持久部署与入口管理

此前工作流只持久化定义，断线清除内存激活状态导致播放器入口消失。现新增持久部署，断线清理运行上下文并保留安装意图，设备就绪后恢复默认启用入口。应用归属用户，MCP 会话与应用部署生命周期分开。

Agent 可查询安装列表、设置默认入口和展示顺序、打开应用、显示终端应用列表、停用和卸载。展示顺序不参与资源调度，资源沿现有设备通道顺序操作，正常结束或停止后释放；占用冲突明确返回，不加入抢占、优先级队列或强制释放。

验证：后端 compile 通过；在线服务已应用 V32。music_player_20261030 修订3登记为默认持久应用，服务热重启和终端重连后自动恢复，status 返回 installed=true、enabled=true、installationState=ready、triggerPageActive=true。终端应用列表下发确认成功；应用设置更新成功，旧 expectedRevision 被 revision_conflict 拒绝。终端最终返回播放器菜单。未执行单元测试，应用列表的实体按键选择仍待实际操作验证。


## 应用具名操作与输入入口（2026-10-31）

已加入 operations、exports、invoke 和当前 device_event 页面附加 buttonBindings，菜单、按钮和外部调用可复用具名操作。Agent 新增 workflow_get_operations、workflow_invoke、device_get_inputs，以及受限 HTTP 凭据签发、查询和撤销。外部操作只使用安装冻结修订，运行记录带来源和操作名，HTTP 凭据仅授权指定操作。V33 新增外部凭据摘要及作用域记录。

device_simulate_input 已开放校验入口，但终端未实现输入注入与关联回执，明确返回 terminal_support_required，不执行替代动作。固件未修改；所需终端配合及完整接入说明见应用输入与外部交互文档 APPLICATION_INTERACTIONS.md。

本轮验证：后端 compile 通过。播放器已升级至修订4，菜单确认 invoke toggle，外部只导出 play、stop。受限 HTTP play 返回202，运行完成并取得音频接受与绿色闪烁回执；stop 运行取得 stopped 回执。相同请求重复调用返回同一 runId，不同参数返回409 request_conflict，未授权操作返回403，撤销临时验证凭据后返回401。临时验证凭据已撤销，未写入文档或配置。

按钮绑定候选通过平台校验；系统导航按键绑定、操作内部递归 invoke 被拒绝。device_get_inputs 正确展示当前菜单的原生确认与焦点移动用途；模拟短按明确返回 terminal_support_required，未发送终端输入。附加按钮绑定的实体按键效果与菜单 invoke 链路仍需后续实际操作验证，不能以校验通过替代真机输入验收。未执行单元测试。

最终完整加载后，MCP 认证正常，HTTP 无凭据调用返回401；外部凭据列表仅返回作用域及撤销元数据。播放器修订4在设备重新就绪后自动恢复，状态 ready、triggerPageActive=true。编译期间开发热重载曾使用不完整扫描结果启动，已在完整编译产物上重新加载并确认恢复。


## 2026-11-01：无需公网服务的自定义处理闭环

新增处理器契约与修订、受限执行端、持久处理任务、租约续期、输出校验、取消超时及工作流等待续接。Agent 可通过 MCP 登记、编排、领取和提交结果；本地执行器 scripts/workflow_worker.py 仅主动访问平台，无需公网IP或入站服务。详见 [自定义处理任务与工作流续接](PROCESSING_TASKS.md)。

验证使用无设备动作的临时定义：三阶段处理包含条件分支，等待点跨服务重新加载保留，最终 succeeded，前序步骤未重放；具名操作输入和返回后的外层输入保持独立。输出结构错误返回422；相同结果提交返回duplicate，不同结果409；同实例重领返回同租约，新实例不能接管旧租约；取消后迟到结果409；等待超时进入expired；执行端撤销后返回401。处理器升级后原修订定义和执行端仍可使用已冻结契约。

临时工作流已删除、执行端凭据已撤销、验证处理器已停用，仅保留运行审计记录。没有部署AI对话应用，没有调用模型或索要模型密钥，未修改固件；按住说话、按键模拟和连续语音仍待后续配合。

2026-11-02 最终核对：后端编译通过，Python执行器语法及命令帮助正常，MCP可读取处理任务契约及 recording→STT→process→TTS 示例，git diff --check 通过。终端当前离线；播放器持久安装及启用记录仍保留，本轮未声称离线设备的页面或新语音应用已经真机验收。未运行单元测试。


## 2026-11-05：账号共享控制与设备命令串行

线上核查确认完整上传路径 `/api/v1/sdui/agent/files` 返回200，根路径 `/files` 返回403 agent_token_scope；线上61个工具没有 idempotencyKey 参数，设备时间仍存在无时区格式。上述问题本轮未修改。

设备上线后，播放器恢复为 ready、前台激活且 busy=false。仅执行 device.volume(value=0) 的工作流仍被“设备正由其他 Agent 使用”拒绝，确认展示会话互斥误伤设备设置。未发送播放或提示音命令，失败的设置不代表设备已静音。

按用户要求采用简单共享模型，不引入独占租约或自动释放机制：

- 同账号调用共享设备展示会话，Token 重置不删除共享会话；每次新操作仍校验设备归属、当前凭据有效性。旧凭据未执行完的临时任务仍取消。
- 取消按调用方身份拦截展示、清屏、播放查询及停止；播放记录按账号校验，仍检查播放标识、连接代际和终端确认。
- 普通操作记录、requestId 幂等查询及取消按账号共享，发起凭据仍用于审计和撤销检查。
- 删除不同工作流之间的整机运行占用；各动作继续经过现有设备命令队列，不把整个工作流当作不可交错事务。同一工作流仍防重复并发运行，交互应用仍使用现有前台切换逻辑。
- 设备命令入口不再要求整机音频/业务空闲；调试保护和底层音频传输协议约束保留。清屏不宣称停止音频。

验证：`./mvnw -q -DskipTests compile` 通过。未运行单元测试；源码编译不代表线上已部署或终端已静音。

编译后线上仅重试静音工作流：首次请求502，使用相同 requestId 重试后创建运行，最终因“设备离线或能力未就绪”失败，未执行任何步骤。静音仍未确认，未发送播放命令。


### 设备恢复后的真机验收

- 播放器前台激活期间，wb_setvolume 修订1以 value=0 执行成功，运行 c061c636-bc88-41db-9c13-edfd923065a8，device.volume 取得 terminal_ack。此前同一设置被展示身份互斥拒绝，本次不再出现。
- 普通 show_content 文字展示成功，操作35f8dc04-0158-42e6-a2ac-b2b204b3fd35，取得 display.section.set 的 terminal_acknowledged。
- clear_display 成功，操作6eb29128-091e-46ae-9a0b-5dff607a248c，确认 display_cleared。
- 随后 workflow_open 成功返回播放器，installationState=ready、activeRevision=4、busy=false、triggerPageActive=true；device_get_inputs 再次确认播放器菜单前台激活。
- 全程未发送音频播放或提示音命令，音量保持本次设置的0。上述是终端协议确认，不代表人工观察屏幕或测量扬声器。
- 本次覆盖持久应用与当前 MCP 的共享控制切换；未创建第二个有效 Token，未执行 Token 重置，跨 Token 同时操作及播放停止链路未作本轮真机验收。
