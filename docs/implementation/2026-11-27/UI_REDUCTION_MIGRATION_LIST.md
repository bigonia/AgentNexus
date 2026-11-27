# UI 功能裁剪：旧内容切换清单

发起日期：2026-11-27。状态：实施切换清单，供发布切换时执行。本次裁剪**不执行数据清理**，也**不要求兼容或自动转换**旧内容；引用已删除能力的旧定义、作品和安装由发布切换阶段按本清单人工处理。

依据：[平台整体功能裁剪记录](PLATFORM_FEATURE_REDUCTION.md)第五节，及终端侧[UI 与 Canvas 精简说明](../../terminal-interaction/lcd085/UI_CANVAS_REDUCTION.md)。

## 一、实施状态（源码级，待真机验收）

| 仓库 | 改动 | 验证 |
| --- | --- | --- |
| AgentNexus（平台） | 原生模板 7→3、删除主题配置、Canvas 仅静态单帧 | `./mvnw compile` 与受影响单元测试通过 |
| SDUI-ESP32-S3（终端） | 三类模板 + 固定外观 + 移除 `display.theme.set`；Command Schema 9→10、UI Schema 4→5 | 源码改动，未编译、未刷机 |
| sdui-studio-web（前端） | 删除主题调试、四类模板入口、Canvas 过程播放 | `pnpm build`（vue-tsc + vite）通过 |

## 二、需人工迁移的旧内容

1. **原生模板**：引用 `status_section` / `chart_section` / `distribution_section` / `gauge_section` 的业务定义（Studio `BusinessDefinition`、工作流 V2、统一 `app` 定义均可），改为 `text_section` / `metrics_section` / `menu_section`，或删除该界面。
2. **外观主题**：已配置的页面风格、主题、色调、自定义配色、调色预设全部失效；平台不再下发 `display.theme.set`。屏幕亮度仍作为设备控制能力保留。
3. **Canvas 动态帧**：使用多帧 `frames` / `fps` / 帧序列的作品（creation）与 `canvas.play` 动作，需改为单张静态画面（`canvas.play` 入参由 `frames`+`fps` 改为单张 `image`；`draw_canvas`/`preview_canvas` 只接受顶层 `text`/`commands`）。
4. **已安装业务/作品**：引用上述能力的旧安装不自动转换，需重新保存定义并重新安装。
5. **终端固件**：以新 Schema（Command Schema 10 / UI Schema 5）重新编译并刷入；旧固件不识别已删除能力。

## 三、删除的能力入口（供排查对照）

- **平台**：`V2SectionCatalog` 四类模板、`ChartSectionValidator`、`DisplayTheme`、`display.theme.set` 命令、Canvas `maxFps`/多帧/帧序列、`sendCanvasFrameOrdered`。
- **前端**：`ThemeTools`、四类模板预览、Canvas 过程播放（`process`/`fps`/`maxFps`）。
- **终端**：`lcd085_display_runtime_set_theme`、`set_status_section`/`set_chart_section`/`set_chart`/`set_distribution`/`set_gauge` 渲染器、四类模板与 theme 的 Schema 声明。

## 四、不在本次裁剪范围

- Lua 自定义页面的定义、引用、版本与部署契约。
- 音频与灯效（含灯光帧序列、`feedback.rgb.sequence.*`）。
