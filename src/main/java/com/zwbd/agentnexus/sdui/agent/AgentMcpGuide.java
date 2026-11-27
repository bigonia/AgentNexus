package com.zwbd.agentnexus.sdui.agent;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/** Task-oriented entry points, rather than a second copy of parameter schemas. */
@Component
public class AgentMcpGuide {
    public static final List<String> TOPICS = List.of("home", "overview", "display", "creations", "apps", "workflow", "business", "interaction", "custom_page", "processing", "diagnostics");

    public Map<String, Object> read(String topic) {
        Object content = switch (topic) {
            case "home" -> Map.of(
                    "purpose", "默认首页使用通用文本、菜单、指标和status_section；双击 + 返回应用选择，选择首页重新进入。",
                    "hooks", "客户端在开始/正常结束/失败/中断时上报page_report_execution。MCP连接本身不会感知整个对话；不让模型逐轮手动打状态。",
                    "identity", "sessionId标识会话，turnId标识本轮，startedAt为本轮开始的Unix毫秒时间戳，结束时保持三个字段不变。每轮时间戳严格递增。",
                    "display", "started显示Thinking；completed显示OK!；failed/interrupted显示失败或中断。5分钟未结束显示超时，不冒充成功。只有前台首页会更新，旧轮和用户离开后的消息不会抢屏；若已展示结果则保留结果。",
                    "templates", "page_list读取终端字段；应用与首页共用status_section(state=doing|success|fail,text)。Thinking和Loading只换文本。执行态同时联动指示灯：doing呼吸、成功/失败闪灯约4秒后熄灭，只在前台首页生效；声音联动仍为预期功能，尚未实现。",
                    "integration", "HTTP POST /api/v1/sdui/agent/home/execution，body包含deviceId，沿用Agent Token及执行权限；也可通过nexus_execute(operation=page_report_execution,arguments=...)上报。不要把Hook配置成调用模型生成提示词。");
            case "overview" -> Map.of(
                    "start", List.of("nexus_discover(name=get_current_user)，再 nexus_read", "nexus_discover(name=list_devices)，再 nexus_read；无设备时向用户获取绑定码，不枚举设备", "按用户目的读取本指南具体 topic，再仅发现需要的操作"),
                    "scenarios", Map.of("临时文字/图片/通知", "display", "作品复用和自定义灯效/Canvas", "creations", "可复用自动化、安装和启用", "workflow", "Studio业务编排和部署", "business", "按钮/菜单/外部操作", "interaction", "自定义布局与设备页面模块", "custom_page", "接入自己的计算或外部服务", "processing", "无响应、部署失败或结果不明", "diagnostics"),
                    "discovery", "nexus_discover() 默认level=use只返回简单使用分组；level=reuse查看已有作品和素材，level=custom查看创作部署，level=all查全部；group/query 获取最多8个摘要；name 获取一个完整契约。nexus_read/nexus_execute 的 arguments 严格遵循契约。无需拉取全部目录。",
                    "boundaries", List.of("工作流 MCP 使用 workflow V2 定义；Studio 业务编辑器使用 studio_* 操作和独立 BusinessDefinition/部署体系，不能把两种 JSON 混用。", "自定义 Lua 是受限绘图模块，不是通用固件开发或任意代码执行服务。", "通用 Agent 提问和输入收件箱当前冻结；不支持自动唤醒离线 Agent；输入模拟需要终端支持。"));
            case "display" -> Map.of(
                    "steps", List.of("文字直接发现 show_content，用 type=text；需要 UI/Canvas/图片时先 get_display_options(deviceId,format)；UI默认列名称，传 sectionType 取单个字段契约", "模板字段以设备契约为准；show_content(type=ui,sectionType,fields) 支持设备已就绪的自定义模板", "播放前按用户要求调用 set_volume(value=0..100)，通过 get_operation 等待设置获终端确认；再 notify/speak。get_notification_options 返回音量能力；无音量读回，不能猜测当前值", "耗时请求保留 requestId，按 operationId 查询 get_operation 到 finished；清屏 clear_display"),
                    "materials", "list_materials 查图片/音频；upload_file 只接收已有标准base64且最多256 KiB。大文件走 HTTP multipart /api/v1/sdui/agent/files；add_material 复用。Lua 源码使用 page_create_module。",
                    "confirmation", "逐通道成功与播放结束不同；get_playback/stop_playback 仅支持带 playbackId 的本地素材音频。");
            case "creations" -> Map.of(
                    "choose", List.of("简单文字直接show_content；颜色或预设直接set_light；通知使用notify；不需要先创建作品。", "有现成内容时nexus_discover(level=reuse)：list_creations按kind查Canvas或灯效；list_materials查图片音频；page_list_modules查Lua模块。", "只有需要自定义时nexus_discover(level=custom)，get_creation_contract(kind)只展开一种创作格式。Lua开发使用custom_page指南。"),
                    "author", List.of("Canvas先preview_canvas验证渲染；灯效按frames/pixels/duration_ms定义完整序列。", "save_creation保存不可变内容版本；修改另存并可传derivedFrom，旧creationId始终引用原内容。保存不操作设备，也不证明目标设备可执行。", "use_creation按creationId使用；Canvas自动渲染下发，灯效展开为现有请求；图片音频仍走自动准备和SD同步，Lua仍走独立部署重启。"),
                    "workflowReuse", "工作流V2和Studio均支持light.sequence、display.canvas，以固定creationId引用同一份作品；V2用with、Studio用步骤with。亮度/次数可运行时覆盖。临时互动也可使用；不加入终端本地binding。Lua仍先部署激活，再通过display.section传字段。",
                    "boundaries", List.of("灯效repeat默认1，0无限，负数非法；可在use_creation覆盖repeat/brightness，不修改保存内容。", "灯光只有现有命令回执，不查询状态、不通知播放结束。平台记录不代表设备当前灯光状态。", "get_operation记录当前进程保留24小时；服务重启或记录过期后不能推断未执行，不自动重放。", "临时操作无需保存。当前作品库支持Canvas和灯效，Lua与SD素材沿用已有管理入口，不统一终端传输格式。"));
            case "apps" -> Map.of(
                    "phase", "统一业务已接入创作、安装与运行：app_install 冻结并绑定角色，app_invoke FIFO 排队运行，app_run 查询，处理器等待经 app_resume 续接；终端规则下沉尚未接通",
                    "steps", List.of("nexus_discover(group=apps,level=custom) 发现统一工具", "app_contract 按需读取 schema、example 或单个 action", "app_review 检查角色、页面、入口、顺序动作及类型引用，执行计划仅为候选", "app_save 新建可省略 appId，更新使用 app_get 返回的 revision；保存不操作设备", "app_install 冻结修订并绑定角色到设备（校验归属与页面模板能力），app_status 查逐设备结果", "app_invoke 传入结构化 input 排队运行具名操作，返回 runId；app_run 按 runId 查询", "processor 步骤进入 waiting_processor，app_run 返回 result_ready 时 app_resume(runId) 继续；app_cancel 取消排队中的运行", "app_control 对安装 enable/disable/uninstall"),
                    "boundaries", List.of("不要将 appId 或新定义传给 workflow_*／studio_*；旧入口在统一运行链路完成前仍按原模型工作", "app_install 只冻结定义与角色/能力校验，尚未向终端下发规则；app_status.terminalRulesInstalled=false", "app_invoke 为 FIFO 串行，排队上限 64；处理器等待不占线程，续接为显式 app_resume；产物字节上传与授权、外部凭据尚未接通", "processor 步骤暂仅支持放在操作顶层，不支持嵌套在 if 或 operation 调用内", "Lua 仍使用 custom.* Section 与 page_* 部署，不增加 moduleId/revision 新语法", "本地缓存页面、菜单动作和可靠续接尚需后续平台与终端实现；候选前缀不是终端能力保证"));
            case "workflow" -> Map.of(
                    "steps", List.of("发现 workflow_get_contract，先读 section=overview，再按需 section=schema/action/template/example；优先带 deviceId 获取真实设备能力", "新建使用 expectedRevision=0，workflow_review 返回字段问题与差异，修正后 workflow_save 获取 revision；保存不操作设备", "external 用 workflow_run；device_event/menu_select 用 workflow_enable 持久安装，再 workflow_status 核对入口是否激活", "workflow_list_events 查按键受理与 runId，workflow_get_run 查逐步结果；部署成功不等于入口激活或动作执行", "修改前 workflow_disable 并等待已有运行结束，workflow_get 当前修订，review/save 完整定义，再启用"),
                    "apps", "workflow_apps_list 每页8项摘要，用 nextOffset 翻页；workflow_status(workflowId) 读取完整冻结定义与状态；workflow_open 切换入口；workflow_app_configure 使用 deployment.revision；workflow_uninstall 保留定义和历史。",
                    "limits", "最多8设备角色、64步骤、4层条件，顺序执行；无循环、并行、定时调度、任意脚本或通用网络请求。引用使用完整 {ref:...}，字符串不做插值。",
                    "separateSystems", "这些操作管理 workflow V2。Studio 的业务编排使用 studio_* 操作，请读 topic=business，不能混用定义、修订号或运行查询。");
            case "business" -> Map.of(
                    "steps", List.of("nexus_discover(group=business,level=custom) 查找 Studio 操作；studio_list_businesses/studio_get_business 读取当前保存定义，不含浏览器草稿", "studio_get_authoring_contract 按 section 读取定义结构、动作和设备页面契约；Studio 使用 BusinessDefinition，不接受 workflow V2 JSON", "studio_review_business 校验完整候选与差异，studio_save_business 按 expectedRevision 保存；新建=0，保存不部署", "studio_inspect_business_deployment 按已保存修订和 localDeviceId/targetDeviceIds 检查依赖；必要时 studio_sync_material，studio_get_sync_job 等待同步完成", "studio_deploy_business 使用稳定 requestId 冻结安装；studio_get_deployment_request 找回丢失响应，studio_get_deployment 查逐设备结果", "studio_get_business_instance 获取冻结实例外部入口契约；studio_trigger_business 使用原 idempotencyKey；studio_get_run/studio_get_deployment_runs 查询结果"),
                    "rules", "studio_ 前缀用于区别工作流体系；内部定义字段仍以契约为准。初始化用 entry.kind=initialization；参数可用 @name 或 catalog 素材引用；不支持工作流V2的if/ref语法。部署快照不随草稿变化。",
                    "example", Map.of("name", "单设备展示", "devices", Map.of("local", Map.of()),
                            "uis", List.of(Map.of("key", "notice", "owner", "local", "template", "text_section", "fields", Map.of("title", "提示", "text", "你好"))),
                            "flows", List.of(Map.of("key", "init", "entry", Map.of("kind", "initialization"), "steps", List.of(Map.of("action", "ui.show", "ui", "notice"))))),
                    "exampleUsage", "这是 definition 候选；先按 deviceId 读取 text_section 的真实模板契约。使用自选 businessId 和 expectedRevision=0 review/save，localDeviceId 绑定真实设备后 inspect/deploy；示例不含音频。",
                    "cleanup", "studio_uninstall_deployment 逐设备确认卸载；studio_delete_deployment 清理记录；studio_delete_business 只允许无部署记录的定义。HTTP业务触发MCP是独立执行入口，不是开发工具入口。");
            case "interaction" -> Map.of(
                    "local", "interaction_get_contract(example=local) 获取单机样例。roles=[local]不选择对端；用input传内容，interaction_update更新当前输入。持久入口可声明home安全启动页，重连只恢复页面，不重放open动作。",
                    "settings", "interaction_list_entries看摘要，interaction_get_entry读取单个冻结定义、默认输入和settingsRevision。interaction_entry_settings用expectedSettingsRevision设置启用、默认和顺序；interaction_remove_entry移除入口。终端列表统一包含已有V2入口并支持翻页。",
                    "crossDevice", List.of("interaction_get_contract 获取完整事件定义和对讲机样例；本机/对端在运行时绑定，不将真实设备ID写进定义",
                            "interaction_review -> interaction_save 保存定义；interaction_configure_entry 加入本机入口，可设置该应用默认目标",
                            "interaction_show_apps 显示可翻页入口；interaction_open 打开入口，未设默认目标时终端选人",
                            "一次性使用 interaction_start，workflowId/expectedRevision 与临时definition二选一；input按inputSchema提供，保持原requestId。example=question演示选择与条件分支",
                            "接收端即时获得页面和回复，不需要相同应用入口；interaction_get 查询逐端实际进展，interaction_end 结束后续行为"),
                    "crossDeviceBoundary", "首版仅当前用户有权访问的在线设备；提示后自动进入，录放音期间等待，只保留最新待进入项。短期互动不作为收件箱，断线/重启不重放；不会自动唤醒外部Agent。",
                    "choose", Map.of("列表选择", "workflow_get_contract(section=example,example=menu)；menu_select 入口，items 用 label/value，选择值引用 {ref:event.value}",
                            "页面按键", "device_get_inputs 获取 A/B/C 名称、原始事件和可配置性；A=plus、B=pwr、C=boot，绑定使用返回的 event，默认用途不代表 C 键可配置；workflow_get_contract(section=example,example=device_event)；避开系统导航与菜单原生键", "多个按钮复用功能", "workflow_get_contract(section=operations) 读取 operations/buttonBindings/exports；workflow_get_operations 核对安装冻结修订", "外部系统触发", "workflow_invoke 调用导出操作；workflow_external_grant 签发指定修订和操作范围的限时HTTP凭据，勿分发管理Token"),
                    "observe", "triggerPageActive 仅来自平台页面快照，不代表实屏渲染确认；按键不触发先 workflow_open 重新下发入口，再 workflow_status(triggerPageActive)，再 workflow_list_events，accepted 的 runId 才能查 workflow_get_run。",
                    "unsupported", "HTTP Agent scene interactions/inputs 路由返回 interaction_frozen。不能将其视为可用提问、自由输入或订阅功能；device_simulate_input 当前返回 terminal_support_required。Lua 绘图 API 不提供任意按键回调。");
            case "custom_page" -> Map.of(
                    "steps", List.of("page_list 查询目标设备页面与字段；已有模板满足需求时直接 show_content 或工作流 display 动作", "需要新布局时编写受限 Lua，文件头声明 SDUI_SECTION_V1，返回 sections[custom.<名称>] 绘图函数；读取本指南 example", "修改已有模块时 page_list_modules 查 resourceId，再 page_get_module 按 nextOffset 读取完整源码；目录每页8项，page_list(sectionType=...) 读取单页字段", "page_get_authoring_context(deviceId,includeModuleSource=true) 获取屏幕/API/字体和原整包；编写完整源码后 page_preview(contextId,source,cases,allowApproximate=true)，检查真实PNG并按诊断迭代；所有页面有通过样例后 page_create_module(title,previewIds,acceptApproximate=true) 保存resource.id；删页需acceptRemovedSections明确接受", "page_deploy(deviceId,requestId,mode=resource,resourceId) 创建持久部署；page_deployments 查询到 awaiting_restart", "用户明确同意中断当前操作后 page_restart(confirm=true)；重新连接后 page_deployments(deploymentId=原部署id) 到 active，并用 page_list(sectionType=目标类型) 核对 available=true", "按实际字段 show_content(type=ui,sectionType=custom.status,fields={message:...})；工作流按 deviceId 获取模板契约后 review/save"),
                    "api", List.of("ui.size() -> width,height；所有绘图只能在渲染函数内进行", "ui.background(0xRRGGBB)", "ui.label(x,y,w,h,text,color,font) -> objectId；font=1正文/2标题/3强调", "ui.box(x,y,w,h,color,radius) -> objectId", "ui.pulse(objectId,low,high,durationMs)；透明度0..255，周期100..60000ms，最多8个动画对象"),
                    "limits", "源码1..65536 UTF-8字节，无NUL或字节码；Lua内存256KiB、每回调100000指令、48绘图对象。坐标和宽高为屏内整数；label单条最多512字节、合计4096字节。字段种类string/number/integer/boolean，按声明传参；string限制按UTF-8字节。内置math/string/table，不开放IO/网络/require/任意脚本加载。",
                    "example", "--[=[SDUI_SECTION_V1\n{\"extension_api\":1,\"sections\":[{\"type\":\"custom.status\",\"title\":\"状态\",\"fields\":[{\"name\":\"message\",\"kind\":\"string\",\"required\":true,\"max_bytes\":96}]}]}\n]=]\nreturn {sections = {[\"custom.status\"] = function(body)\n local w,h = ui.size()\n ui.background(0x09121C)\n ui.label(0,0,w,h,body.message,0xFFFFFF,1)\n return true\nend}}",
                    "recovery", "模块整包替换，不能覆盖内置类型；mode=native 停用，page_rollback 回退也创建新部署并需重启；当前操作和其他自定义页面可能受影响。active 只证明加载，实际展示还须验证；平台隔离预览验证语法/声明/执行预算、缺字与溢出；设备身份未完全匹配时为approximate。模块保存和新部署必须有预览来源；历史回滚保留恢复语义，非本次视觉验证。");
            case "processing" -> Map.of(
                    "steps", List.of("processor_get_contract 按需读取执行端协议；processor_save 登记输入输出和 retrySafe 契约，不会上传或启动代码", "processor_worker_create 签发受限凭据，本地执行程序主动领取任务，无需公网地址", "workflow_get_contract(section=example,example=processing)，process 步骤调用已登记修订，输出引用 steps.<id>.<必填字段>", "processing_claim -> 必要时 processing_renew -> processing_complete；提交相同结果不重复续接", "waiting_processor 等待执行端；result_ready 查看原因，切回应用后 workflow_resume；不要重放此前设备步骤"),
                    "boundary", "执行端仍需自行编写和运行。只有声明安全重试的处理器可有限重投，默认不重投未知效果；不会自动启动外部Agent。");
            case "diagnostics" -> Map.of(
                    "decisionTree", Map.of("找不到操作", "nexus_discover() 查看 access 和分组；工具不在目录可能未授权，不能通过猜名称绕过", "设备动作没有结果", "get_operation(operationId 或原 requestId)，查询原请求；unknown 不表示没有执行", "工作流按键没反应", "workflow_status -> workflow_list_events -> workflow_get_run；区分入口未激活、事件拒绝、运行失败", "自定义页面不可用", "page_deployments 摘要定位后按 deploymentId 读完整诊断，再 page_list；区分离线快照、awaiting_restart、runtime_failed、drifted及实际available", "保存冲突", "workflow_get 重新读取当前revision，合并后 review/save；应用排序使用deployment.revision", "资源忙", "等待实际播放结束或正常停止再试；不抢占、不强制释放、不重放离线动作"),
                    "evidence", "报告已验证的确认点，保留原 error/detail；不要把受理、入队、保存、安装、加载或播放开始说成物理效果完成。取消只阻止后续检查点动作。");
            default -> throw new IllegalArgumentException("未知指南主题");
        };
        return Map.of("ok", true, "topic", topic, "guide", content,
                "nextAction", "通过 nexus_discover(name) 读取当前权限下的准确参数契约，再按 callVia 调用。指南操作名不代表当前已授权。");
    }
}
