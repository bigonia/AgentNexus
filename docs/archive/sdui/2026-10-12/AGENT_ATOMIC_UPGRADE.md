# Agent 原子能力升级：Canvas 自由绘制、契约与可靠性

日期：2026-10-12。来源：lcd085.v3 真机联调问题 1～11 及后续语义确认。本文指导本轮实现，不涉及业务编排、细粒度权限或终端固件升级。

## 已确认的产品语义

图片展示已有 PNG/JPEG 资源，平台转换适配。Canvas 用于自由绘制，默认一帧静态，多帧为可选扩展，不以动画定义 Canvas。重设计 Agent Canvas 入口为 draw_canvas，不保留旧 play_canvas 外部通道；业务运行时和内部调试台可继续使用既有传输服务。

Canvas 提供 text 字面渲染与 commands 基础绘制；二者可组合。text 保留原文、显式换行，无圆框，不解析脸型、不内置表情库；默认黑底白字、居中、固定边距、有限可读字号，第一版不自动折行。resolution 默认 128，可选 16/32/64/128；colorBits 默认 4，可选 1/2/4，执行前与目标设备真实能力取交集。坐标以逻辑画布为准，由平台最近邻放大到终端原生尺寸；模型无需铺满 128 像素块。

单帧在顶层提交 text/commands；多帧用 frames 数组，每帧是 text/commands 对象，顶层共享 resolution/colorBits；只有多帧需要 fps。不能同时提交顶层内容和 frames。未知参数、小数整数、非法分辨率/色深、越界坐标均明确拒绝，不静默忽略或截断。

## 反馈采纳与实施要求

| 反馈 | 定案 |
| --- | --- |
| 1 参数无出口 | Canvas schema 暴露 resolution/colorBits，档案对外仅承诺已实现的绘制输入与转换能力 |
| 2 非法尺寸照收 | 校验逻辑尺寸，不把源文件尺寸与逻辑尺寸混为一谈；新版 Canvas 不依赖上传文件绘制 |
| 3 不回显 | 返回逻辑分辨率、面板输出尺寸、色深、实际帧数/帧率、文字字号等 |
| 4 工具同义 | show_image 展示已有资源，draw_canvas 自由绘制，单帧默认、多帧可选 |
| 5 无示例 | surface.canvas.examples 含文字、基础绘制、多帧例子 |
| 6 无预览 | preview_canvas 复用同一渲染/量化链路，返回最终 PNG；不发送终端、不清除画面 |
| 7 双份全量 | content 默认摘要、structuredContent 完整；提供显式 text 格式供不支持结构化结果的客户端，避免两处同时全量 |
| 8 全量档案 | get_profile 支持固定范围 all/operations/ui/audio/image/canvas，返回完整契约 profileId，非任意路径查询语言 |
| 9 speak 500/堆栈 | 修复所有前置空值，执行前验证必填/类型/额外参数；MCP 返回结构化工具错误，HTTP 400，内部异常仅服务端记日志，禁止返回堆栈 |
| 10 插值不透明 | Canvas 固定最近邻；照片展示保留适合普通图片的转换，不混用语义 |
| 11 调用方承担放大 | 平台执行逻辑分辨率到面板尺寸的映射，预览呈现量化后的实际输出 |

## 字体和溢出

字体链由部署配置指定可访问字体文件，顺序回退；未配置时使用 Java 运行环境字体作为开发回退，部署应使用已核验、可合法分发的字体。选择能显示字符的字体、统一基线，不强求等宽。检测缺失字形，返回 missing_glyphs 和字符/码点；不可用方框静默代替。组合字符需按实际字形布局检查，不承诺彩色 Emoji 或任意复杂文字塑形。

逐行测量实际渲染边界，在最小字号仍无法完整容纳时返回 text_overflow；不截断、不无限缩小。不支持的控制字符明确拒绝。返回字号、覆盖检查结果；有预览不等于物理屏幕已验收。

## 输入、输出与执行

commands 第一版为 pixel/line/rect/circle，颜色 #RRGGBB；所有坐标为逻辑整数，正尺寸、边界严格检查；总命令数和帧数设上限，单次资源提交，无资源库。预览与执行生成同一量化结果，返回生效参数。静态图同样复用 canvas open/frame/close 协议；执行等待控制 ACK，有序同步发送每一帧。

所有入口继续账号范围鉴权、能力门禁和简单审计。预览不要求设备在线，但要求设备归属和已知能力。档案内容变化导致 profileId 更新，缓存应刷新。

## 验收与进度

依次：可靠性和契约 → 自由绘制与字体渲染 → 预览 → 信息封装 → 文档/导出更新。验证包括编译、前端构建、实际 MCP SDK 发现、缺参数/未知参数/非法尺寸、缺字/溢出、预览与绘制结果一致性。不为测试自动重启终端、不外放音频。

初始状态：方案已确认，开始实现。实际验证结果与限制追加在本文末尾。

## 已实现接口与示例

HTTP POST `/api/v1/sdui/agent/devices/{deviceId}/canvas`，JSON 请求体；预览为同路径 `/preview`。MCP 分别 draw_canvas / preview_canvas，在同一参数对象内增加 deviceId。旧 Agent play_canvas 已移除，原 multipart Canvas 输入不再接受。

单帧字面渲染：

```json
{"text":"开发完成\n(^_^)","resolution":128,"colorBits":4}
```

低分辨率自由绘制：

```json
{"resolution":32,"colorBits":4,"commands":[{"type":"rect","x":4,"y":4,"width":24,"height":24,"color":"#00FF00","fill":true}]}
```

可选多帧：

```json
{"resolution":128,"colorBits":4,"fps":2,"frames":[{"text":"(^_^)"},{"text":"(-_-)"}]}
```

帧内先绘制 commands，再居中文字。commands 最多 256 项，每次最多 120 帧；所有帧共享调色板与尺寸。1/2 bit 使用黑白/四级灰度，4 bit 使用固定 16 色调色板，预览显示量化后的结果，而非原始真彩色图。

MCP 预览在 content 返回 image/png 图片，structuredContent.detail 返回生效参数，图片不再同时作为 base64 放入结构化结果。HTTP 预览在 detail.previewPng 返回有序 PNG base64 数组。执行只返回参数，不回传图片。

get_profile 参数 scope 为 all（默认）/operations/ui/audio/image/canvas；HTTP 两类档案 GET 接口也支持 ?scope=canvas。子集保留全量 profileId。默认 content 仅摘要，structuredContent 为完整结果；get_profile(format=text) 仅返回文本全量，供不暴露结构化结果的客户端使用。客户端应验证能把 structuredContent 交给模型，不能把 SDK 接收成功当成所有客户端都已适配。

### 部署字体

设置 `sdui.agent.canvas.font-files` 为逗号分隔的字体文件绝对路径，顺序即回退顺序；字体加载失败明确阻止启动，避免静默换字库。Java 可加载的 TTF/OpenType 字体需在目标环境验证；当前未随项目分发字体。未设置时使用运行环境字体，仅适合开发验证。

缺字返回 missing_glyphs，reason 列出字符与 U+ 码点；溢出返回 text_overflow，不发送终端。暂不承诺彩色 Emoji、任意复杂文字塑形和视觉等宽；组合字符的外观以最终预览验收为准。

### 实施结果

- 已完成自由绘制、单帧默认、多帧可选、逻辑尺寸/色深校验与回显、最近邻放大、字面排版、缺字/溢出失败、共用量化预览。
- 已修复 speak 缺 text 时审计 Map.of 空值导致的异常；MCP 执行前校验必填、类型、范围及未知参数。HTTP 请求 DTO 拒绝未知字段，音量/亮度/灯光整数不再接受小数。接口兜底错误不返回 Java 堆栈；全局 server.error 禁止 trace/exception/message。
- 已完成档案子集查询、摘要与结构化数据分离、五类页面与 Canvas 示例，更新前端导出说明。契约更新导致 profileId 变化。
- 后端编译和前端 build:test 通过。实际接口 22 项验证通过：参数缺失、未知字段、非法尺寸/色深、小数、缺字、溢出、四档预览、字面文字、多帧输入、档案子集/文本格式、HTTP 错误和静态绘制。
- 真机仅发送一次 32×32 绿色矩形静态画布，输出 128×128，取得 ACK；未外放音频。中文加颜文字预览已生成并目视确认，无截断或方框。实际终端物理像素效果仍需人工确认。
- 验证记录位于本地生成文件 logs/agent-canvas-upgrade-check.json，不含凭据。当前 14 个 MCP 工具。
- 最后一次标准 MCP SDK 检查通过：初始化、14 工具发现、设备清单和按 profileId 去重查询。编译触发后端开发热重载后，最新设备查询两台均离线，未主动重启或重连终端；静态绘制 ACK 是热重载前取得的结果。后续物理验收需设备恢复在线。
