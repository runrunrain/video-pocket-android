# 公开 HLS 点播的缓存与封装

适用于页面已为自身播放器公开的无加密 HLS 点播：RFC 8216 VOD，以 `#EXT-X-ENDLIST` 结束，分段为 MPEG-TS 或带单一初始化段的 fMP4。不涉及接口注入、隐藏源或凭据复用。

## 发现

长按命中元素、页面内可见的 `<video>`、或页面为播放器发布的定义（`flashvars_<id>.mediaDefinitions`，`format` 为 `hls`/`mp4`，仅 https，`mp4` 需以 `.mp4` 结尾）合并去重后进入「保存视频 · 选择清晰度」。浏览页工具栏的「保存视频」按钮走同一逻辑，不依赖长按位置。`height`/`quality` 决定菜单里的档位标签，正在播放的档位标「正在播放」。

## 下载

原生 `HttpsURLConnection`：不带 WebView Cookie，不跟随重定向，Referer 只带页面 origin（部分 CDN 只向带 Referer 的播放器请求供片）。每段按 188/192/204 字节同步字节校验，错误页和截断包直接失败；总时长 1 小时，总体积默认不限，可在设置中调整，单段 32 MiB。清单解析保持"未知即拒绝"：任何 `#EXT-X-KEY`、直播或滑动窗口、`#EXT-X-DISCONTINUITY`、字节范围、独立音轨渲染组都不支持。

## 封装

TS 分段拼接后用 `MediaExtractor` + `MediaMuxer` 无损封装为 MP4，不重新编码；minSdk 29 起平台封装器支持 B 帧。任何一步失败都回退为 `.ts` 文件（播放器按内容识别），并提示「TS 封装」。fMP4 分段直接拼接。

## 验证

`tools/dev-check.sh` 跑全部单元与 fixture 测试；`tools/dev-apk.sh` 产出调试签名的 QA 包；真机验收见 `tests/manual-qa.md`。

## 已知风险

- 部分 CDN 按 TLS 指纹拒绝非浏览器客户端的握手（本机 Windows OpenJDK 直连被对端断开，经代理正常）。Android 使用 Conscrypt，指纹不同，需真机确认；若真机出现握手失败，再评估由页面脚本代取分段的方案。
- `MediaMuxer` 对含 B 帧的样本依赖 Android 10+ 的实现；失败时保留 `.ts`。
- `mp4` 定义若指向返回 JSON 的解析接口而非以 `.mp4` 结尾的文件，当前不列出（本地区该接口返回空数组，无法验证）。
