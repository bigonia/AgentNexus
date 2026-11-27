# SD 资源库预览

`GET /api/v1/sdui/resources/{resourceId}/preview` 使用现有登录鉴权和租户隔离，直接返回二进制内容，不包装 ApiResponse。

- `png` / `jpeg`：校验 SDR1 后返回原始文件字节，Content-Type 分别为 `image/png` / `image/jpeg`，不缩减为调色板颜色。
- `lua_ui`：校验 UTF-8 源码后提供纯文本预览，不执行源码。
- `pcm_s16le`：从 SDR1 提取 PCM 并封装 WAV，Content-Type 为 `audio/wav`。
- 当前用户资源不存在返回 HTTP 404；文件不可读或格式损坏返回 HTTP 500。
- 响应使用 `Cache-Control: no-store`，不新增配置或数据库字段。

前端通过带鉴权的 Blob 请求预览，支持图片点击放大、音频播放、加载失败重试；切换或关闭时取消请求并释放 URL。终端已关联资源显示资源库副本；元数据不一致时禁止代用，仅存在终端的文件暂不支持浏览器预览。

验收：上传 PNG/JPEG 和 WAV/MP3 或 SDR1 后点击预览；检查图片尺寸、颜色和放大，检查音频播放；快速切换资源并关闭抽屉，确认不出现旧内容、音频停止；检查不存在资源、跨租户访问和损坏文件的错误状态。
