# 本地页面规则重构：预载页面、本地切页与增量更新

日期：2026-11-30。状态：**终端已提交并推送，平台首轮源码与专项验证完成，待真机联调**。对象：终端本地规则（binding）与页面切换路径。
本文只维护**已实现的**预载页面、本地切页与数据增量更新。落地之后的后续设计（执行粒度、本地资源交互）另见[本地执行粒度与资源交互](LOCAL_EXECUTION_AND_RESOURCES.md)，不并入本文。
这是一次跨模块实现重构，涉及业务编译、页面下发、终端能力与额度记账；各模块的现行行为见其 `BASELINE.md`。
额度记账（第一阶段）的定位与改法见[场景额度记账](../../modules/runtime-scenes/2026-11-30/SCENE_QUOTA_ACCOUNTING.md)。

## 一、为什么要重构

现在切一页要一个网络来回：终端把按键上报给平台，平台推一屏内容回来，终端现场建界面。`home_demo` 实测 300～500 毫秒。

规则是预载的——安装时一次性下发整份规则投影，之后常驻终端。但**页面内容不在那份投影里**，切页时随 `display.section.set` 单独下发一屏。所以预载只省下"切页时不用重装规则、不用重签 token"，没有省掉那趟网络，也没有预置任何界面对象：终端拿到配置时手里一个页面都没有。

终端本地解释器目前只认三类动作：单色灯、录音开始/停止/切换、向平台上报。**没有页面切换，也没有页面存储**。这是本次重构要补的两样东西。

## 二、目标与非目标

目标三条：页面与规则一起下发，切页在本地完成；字段值可增量更新；平台仍能异步知道前台在哪一页。

非目标：不改页面模板和外观；不引入页面脚本、表达式或字符串拼接；不承诺断网可用；不改变"额度是整机共享"这个前提，只把记账改对。

## 三、方案

安装包从"只有规则"扩成"页面 + 规则"，页面记录里带自己的规则组标识，切页一步完成渲染和激活：

```json
{"revision":"home-r1","initial_page_id":"dash","pages":[
  {"page_id":"dash","scene_id":"dash-rules",
   "body":{"type":"metrics_section","items":[{"label":"电量","value":"{battery}","unit":"%"}]},"values":{"battery":"87"}},
  {"page_id":"menu","scene_id":"menu-rules","back_page_id":"dash",
   "body":{"type":"menu_section","title":"功能","items":[{"label":"UI 样例","token":"local:ui_samples"}]}},
  {"page_id":"ui_samples","back_page_id":"menu","body":{"type":"text_section","text":"本地内容"}}
 ],"scenes":[
  {"id":"dash-rules","bindings":[{"trigger":"button.pwr.short_press","steps":[{"do":"page","name":"menu"}]}]},
  {"id":"menu-rules","bindings":[{"trigger":"menu.select.ui_samples","steps":[{"do":"page","name":"ui_samples"}]}]}
 ]}
```

新增的本地步骤 `do: page` 一次做两件事：渲染这一页、激活这页的规则组。两件事必须原子，否则会出现"屏幕换了、规则还没换"的空窗——那段时间按键响应的是上一页的规则。

切页之后平台要能知道前台在哪，但**不能等它**：上报异步发出，渲染不等回执。这是"执行与观测解耦"的同一条原则。上报分离安装修订 revision、启动 session_id、切页 front_seq、观测 state_seq 与每页数据 data_revision；A→B→A 的前台序号不同，迟到上报不能倒退当前页。

数据增量走一条独立消息，只带页号和新值：

```json
{"name":"display.page.patch","body":{"revision":"home-r1","page_id":"dash","data_revision":1,"values":{"battery":"87"}}}
```

页面里 `{battery}` 是整值占位，替换整个字段值，不做字符串拼接——不引入模板语言。约束是**只能改值，不能改结构**：改页面长相等于重装。

最后一条硬约束：**切页只能有一个归属**。平台流程里的 `ui.show` 和本地 `do: page` 不能对同一页都生效，否则会闪一下又跳回去。判定按具体入口与步骤路径进行：连续本地前缀里的固定本机显示编为 page，平台续接只执行冻结计划中剩余步骤；不能按目标页全局删除 ui.show，初始化、外部入口与动态值仍保留各自执行语义。

## 四、必须同时成立的边界

内存要实测。十页原始 JSON 只有几 KB，解析成对象树会放大几倍，渲染成界面对象更重。可以先只存原始文本、切页时解析，用几毫秒换内存。

平台前台状态允许短暂滞后。本地切了页、上报还没到，这期间平台认为你在上一页；页面相关输出携带 expected:{session_id,revision,front_seq}，由终端在提交锁内拒绝过期写入；平台入站事件按连接代次和序号校验，续接保留收到的上下文。观测是最新状态合并，不保证完整访问日志。

失败要有兜底。页面缺失、解析失败、渲染失败时保留原页并给出可读原因，不能停在空白屏。

## 五、阶段

第一阶段是额度记账，纯平台侧、不动固件：没有规则的页面不再分配规则组，平台自身的首页状态页与应用选择页不占业务额度，并清理同业务的重复生效部署。做完 `home_demo` 从 7 格降到 3 格，双击 A 不再报 `9 超过上限 8`。细节见[场景额度记账](../../modules/runtime-scenes/2026-11-30/SCENE_QUOTA_ACCOUNTING.md)。

第二阶段只做一条链验证核心假设：预置 `dash` 和 `menu` 两页，加 `do: page`，按 B 在本地切。验收看三件事——切页不再有网络来回、记录耗时与内存、平台没有重复下发同一页。这一步需要终端加页面存储和一个本地步骤类型。

第三阶段是全量页面预载、增量值更新与异步前台上报。

第四阶段才谈页面与规则组的额度解耦，让页面数不再等于规则组数。那是协议级改动，与前三个阶段分开评估。

## 六、未决

首版已确定：RAM 保存页面 JSON，最多16页，单页 body 2048字节，整包 body 8192字节，完整请求9216字节；整包替换。前台最多每250ms合并上报，缺失可查询。值由平台推送，不新增设备遥测绑定。数据更新在终端仍重绘整页。内存峰值、物理可见切页耗时及两板型实际容量待设备测量。

## 七、与既有文档的关系

本文取代 `docs/modules/display-audio/2026-11-30/` 下先前的方案稿（已删除），因为这是一次跨模块实现重构，不是单模块的升级讨论。终端侧事实以兄弟仓库 `SDUI-ESP32-S3` 源码为准；平台侧现行行为见[显示、音频与能力包装基线](../../modules/display-audio/BASELINE.md)、[部署运行与场景管理基线](../../modules/runtime-scenes/BASELINE.md)、[业务配置基线](../../modules/business-configuration/BASELINE.md)。

## 八、2026-11-30 首轮实现与验证边界

授权：用户要求先升级终端，随后明确要求提交推送终端并开始平台开发。终端提交 [1cffc55](https://github.com/bigonia/SDUI-ESP32-S3/commit/1cffc55) 已推送 origin/main；尚未构建或刷机。平台本轮只修改工作区，未提交、发布或进行真实设备联调；保留开始前已存在的首页、返回和统一业务等改动。

平台源码位置：v2/business 的 BusinessPage、LocalPageLayout、BusinessConfig/Validator/Service；V2DeploymentRuntimeAdapter 页面目录与菜单投影；SceneCompiler 连续前缀；LocalPageService/EventSink 前台及变量状态；PlatformRequestService 条件执行与消息字节预算；DisplayCommandService 复用页面/patch；LocalPageController 管理 API。旧 PhysicalTriggerRouter 的按键上报后再远程触发路径已删除，观测不再占用 binding 步骤。

当前覆盖 Studio 冻结部署路径：结构完整的本机原生页面预载，动态标量显示可复用已安装页面并 patch；数组结构需要运行时生成、Lua/图片/Canvas 仍走对应显示能力，不伪造占位结构。页面 ID 使用业务与 UI key 的稳定散列，平台保留 uiKey 区分无规则结果页；从初始页的本地跳转边生成固定父页树，不建立运行时页面栈。菜单项 local: 调用当前组 menu.select 绑定；报告 token 独立签发，保留 flowKey。

统一 apps 新内核的 terminalRulesInstalled 仍未接通，本轮不把该历史未完成项算成已完成；它的直接 page.open 可继续调用平台显示。旧部署恢复时不会读取新草稿重编译，要获得本地页面目录应重新部署。持久化页面目录使用已有 JSON 快照列，无新增数据库表或迁移。

协议版本统一为 Command Schema 12 / UI Schema 8。容量校验按整机合并包进行；无绑定页不产生空规则组，业务额度预留首页/应用选择两格。同业务替换沿现有替换部署路径，在终端确认后清理旧生效实例与 token，未执行生产历史记录清理。

管理 API（均校验设备归属，写操作沿设备队列）：

| 方法与路径 | 行为 |
| --- | --- |
| GET /api/v1/sdui/devices/{deviceId}/local-pages/front | 读取已观测前台；缺失返回空对象 |
| POST 同前缀 /query | 查询终端当前前台；响应表示命令结果，状态由独立事件更新 |
| POST 同前缀 /{pageId}/show | 显式显示已安装页面 |
| PATCH 同前缀 /{pageId} | body={values:{已声明变量:字符串}}；平台分配递增数据修订 |

变量按模板字段声明为稳定 v0/v1 等内部名称，调用前从实际安装投影/快照识别，不通过接口修改页面结构。连续 patch 串行处理；超时意味着值状态未知，后续自动更新要求重装，不猜测终端结果。临时恢复附带观测到的前台条件，图片工作线程保留原续接条件，执行自己提交的视图后推进该上下文。

已执行平台编译和本地规则协议专项验证；具体最终命令与结果见下方验证记录。尚未覆盖真机按键、延迟网络、部署重连、录音冲突、实际内存与面板可见耗时。未执行前端改造和前端构建；现有业务步骤编辑格式不变。

### 本轮最终验证记录

- `./mvnw -q -DskipTests compile`：通过。
- `./mvnw -q test -Dtest=LocalPageProtocolTest`：8个专项用例通过，覆盖菜单本地编译与顺序边界、目录/步骤持久化往返、无规则页面身份、A→B→A 迟到事件、连续 patch、超时后的值状态未知、导航中的安装修订切换与菜单 Schema 准入。
- `git diff --check`：通过；关联本地文档链接与 JSON 示例完成离线检查。
- 上述均为源码/本地专项验证，未启动真实数据库/完整应用、执行前端构建、刷机或真实平台设备联调，不能据此确认 home_demo 实测耗时与内存改善。
