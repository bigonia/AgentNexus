# Lua 页面本地预览

复用相邻固件仓库 `SDUI-ESP32-S3/components/sdui_lua_ui/sdui_lua_ui.c` 和 Lua 5.4，在主机上运行 LVGL 9.4.0 软件渲染。板卡锁、内存分配和日志使用主机适配，绘图函数、声明检查、Lua 内存与指令预算沿用固件实现。不会连接或修改设备。

```sh
python3 scripts/lua-preview/build.py
python3 scripts/lua-preview/generate_weather.py
python3 scripts/lua-preview/serve.py
```

访问 http://127.0.0.1:18089/ 。Python 渲染包装依赖 Pillow；如本地没有，使用 `uv run --with pillow scripts/lua-preview/serve.py`。编译器需要 clang，原生依赖和可执行文件保存在 `target/lua-preview/`。

任意 Lua 页面可以直接输出 PNG 和文字溢出诊断：

```sh
python3 scripts/lua-preview/render.py source.lua body.json output.png
```

`body.json` 是终端平铺 Section，例如 `{"type":"custom.weather", ...fields}`。可用 `--tick 500` 查看动画在指定时间点的画面。一次渲染运行在独立子进程，有超时限制，不复用模块内的随机数或内存状态。

本地服务的 `POST /api/render` 接受 `source`（省略时使用天气组合模块）、`body`、`tick`，返回 PNG base64 和结构诊断。仅监听 loopback；此接口不是生产部署服务，也不会保存或下发页面。在线预览站点只提供固定样例，实时编辑需要本地服务。

## 宿迁天气对照

素材位于 `src/main/resources/static/lua-weather/`：`weather.lua` 为天气源码，`module.lua` 同时保留原骰子页面，`application.json` 为平台应用定义，`fields.json` 是本次真实下发的输入，`weather-data.json` 是 Open-Meteo 原始快照。PNG 由组合模块生成，预览的模块 hash 与设备部署核对。

本轮是有时间戳的天气快照对照，不包含定时更新。在线预览中的晴天、低温、降雨是明确标记的布局样例，不是真实天气报告，也不操作真机。

边界：128×128、RGB565、三档字体均为 Montserrat14 + 内置 SourceHanSansSC14 回退。这与 LCD_085 源码的基础字体配置一致，但无法证明当前设备的 LVGL 版本、字体分区和 TTF 加载状态相同。没有模拟网络、业务菜单、物理按键、设备内存碎片或面板亮度；编译及截图通过不代表实机视觉验收。

## Doing 动态预设原型

`src/main/resources/static/lua-doing/doing.lua` 提供 `custom.doing`，只有一个必填 `text` 字段（最多24字节，短文案）。三个同心圆使用现有 `ui.pulse` 原生动画，循环1600毫秒，无 Lua 逐帧回调。Thinking 与 Loading 只替换文字，不增加模式或业务状态。

```sh
python3 scripts/lua-preview/build.py
python3 scripts/lua-preview/generate_doing.py
python3 -m http.server 18090 --bind 127.0.0.1 --directory src/main/resources/static/lua-doing
```

访问 http://127.0.0.1:18090/ 查看真实 Lua/LVGL 分时渲染导出的循环 GIF。生成器检查缺字、文字溢出并输出渲染报告。当前桥接不提供文本居中接口，原型按中文／英文估算宽度定位；任意混合文案仍需视觉核对。内置字体缺少“载”字，默认样例使用 Thinking、Loading，另提供“正在思考”中文样例。正式预设升级时需处理字体覆盖和准确居中。

本原型仅作视觉调试，不发布 Lua 模块、不修改设备已选页面、不下发 sd1，也不接入 Hook 或安装进度。
