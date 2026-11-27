# 平台 Lua 静态预渲染 Worker

首个 profile 为 `lcd085-static-v1`（128×128，RGB565，Lua 5.4.8 / LVGL 9.4.0）。这是 **approximate**：设备未上报桥接、LVGL 与实际加载字体指纹，不代表实屏一致性验收。

## 构建与部署

在仓库根目录构建，不依赖相邻固件目录，也不在在线请求中编译或下载：

```sh
docker build -f ops/lua-preview/Dockerfile -t agentnexus-lua-preview:build .
docker image inspect agentnexus-lua-preview:build --format '{{.Id}}'
```

将输出的 `sha256:...` 配置为 `sdui.lua-preview.image`（环境变量 `SDUI_LUA_PREVIEW_IMAGE`）。跨主机部署使用推送后仓库的 `name@sha256:...`；提前拉取镜像，运行时禁止自动拉取。`sdui.lua-preview.runtime` 默认 `docker`，可指定平台运维提供的容器 CLI 路径；不是任意 shell 命令。

`SDUI_LUA_PREVIEW_PREVIEW_BASE_URL` 配置已部署 Studio 的 origin（例如 `https://studio.example.com`），省略时返回相对 `/lua-previews/{id}`。页面使用现有管理员登录与资源用户工作区，必须切换到相应资源所属用户。普通资源用户目前不能网页登录，本功能没有新增公共分享或把 Token 放入链接；其 Agent 直接读取 MCP 图片。

后端启动时执行 Flyway V48，新增 context/preview 元数据、独立 PNG、持久资源验证来源，并为部署记录新增冻结验证信息。上下文和图片保留 24 小时，小时级清理；正式资源与部署验证来源长期保留。默认未配置镜像时预览返回 `preview_unavailable`，不退回宿主机执行 Lua。

平台主机需安装容器运行时，后端运行账号需有启动该固定镜像的权限。服务内部设置并发2、单用户并发1；满载立即 `preview_busy`，首期不排队。每用户最多128条有效上下文/预览，防止图片和源码无限占用。多实例部署时此并发是实例级限制，配额为数据库级；运维需限制副本/容器主机总容量。

容器禁网、非 root、只读根目录、无附加 capabilities、禁止提权、128 MiB 内存、1 CPU、16 PID、16 MiB 临时盘；没有宿主目录/套接字挂载，也没有平台 Token。整批预览为同步调用，8秒执行窗口，清理最多2秒；超时强制删除容器。宿主 Docker 访问凭据只供平台运维，不提供给外部 Agent。

## MCP 最短路径

1. 通过 `nexus_discover(name=...)` 获取准确参数；以下操作均需创作权限。
2. `nexus_read(operation="page_get_authoring_context", arguments={deviceId, includeModuleSource:true})`。
3. 修改完整模块；`nexus_read(operation="page_preview", arguments={contextId, source, allowApproximate:true, cases:[{id:"normal", sectionType:"custom.status", fields:{message:"Ready"}}]})`。
4. 检查 PNG 图片块与 `cases`。`imageIndex` 是图片列表中的位置，不计开头的文本块；失败样例仍保留其他成功图片。HTTP/MCP 取得同一记录的相同 PNG 字节。
5. 所有声明页面均有成功样例后，`nexus_execute(operation="page_create_module", arguments={title, previewIds:[...], acceptApproximate:true})`。多个凭据必须同用户、同 context、源码和 profile，联合覆盖整包。删页需 `acceptRemovedSections`；不声称同名函数行为不变。
6. 原 `page_deploy` → 查询 → 用户同意后 `page_restart`；不会自动重启。新部署冻结验证来源，并在准备/选择配置阶段用真实终端 boot hash 再核对基线。

`page_create_module` 不再接受 source。HTTP 对应 `/api/v1/sdui/agent-authoring/lua/operations/{operation}`；读取 `/previews/{id}`、`/images/{index}`、`/source`、`/inputs` 均受归属和创作权限限制。旧 `/devices/{deviceId}/lua-ui/select` 已移除，选择模块必须经过部署服务。上传旧 SDR 文件只能进入资源库，没有设备对应预览来源的新部署会被拒绝。历史回滚仅从既有部署的 previous 配置生成，并明确标记“历史版本恢复（非本次视觉验证）”。

## 固定输入与本地检查

```sh
python3 ops/lua-preview/build.py
python3 ops/lua-preview/check.py
python3 ops/lua-preview/worker.py < ops/lua-preview/fixtures/weather.json
```

本地检查需要 Python3/Pillow、clang、git、联网下载锁定的 LVGL/cJSON；只供开发验证，不是服务的宿主机后备通道。输出 PNG 为 base64，诊断包含 label 的坐标、文字、高度和缺字码点。`fixtures/weather.json` 为固定天气快照，不联网获取天气、不接触设备。

`profile.json` 固定渲染输入 SHA、LVGL commit 和字体身份。构建前检查逐文件 SHA；后端 classpath 的同名 profile 必须与镜像一致，否则拒绝结果。LVGL/cJSON 下载有版本/校验约束，所有终端桥接与 Lua 源码已快照到本目录。上下文、预览及发布来源还绑定当前不可变 Worker 镜像身份；镜像改变即使profile文件未变也必须重新预览。升级这些文件需同步两个 profile 并重新构建镜像。最终部署身份以不可变镜像 SHA 为准。

桥接快照来自 `SDUI-ESP32-S3/components/sdui_lua_ui`，除两处预览适配外沿用真实绘图/声明/预算实现：固定 `math.random` 初始种子20261126，并运行时拒绝重新设种子和 `ui.pulse`。这是静态预览限制，不修改终端固件。LVGL 为 MIT，cJSON 为 MIT，Lua 的版权/许可见 `firmware/components/lua54/doc/readme.html` 及各源文件；镜像分发应附带这些上游许可。

## 当前验证边界

已完成本机原生编译、真实 PNG 与固定样例/预算诊断、后端编译及相关既有测试、前端类型检查与构建。当前开发机无 Docker，因此容器构建/隔离运行、V48真实数据库迁移、完整外部 MCP 权限与网页字节对照仍待具备部署环境后验收。未部署线上、未重启设备；不能将上述代码检查标为实屏验收。
