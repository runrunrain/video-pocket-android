# 公开 HLS 点播的缓存与封装

适用于页面已为自身播放器公开的无加密 HLS 点播：RFC 8216 VOD，以 `#EXT-X-ENDLIST` 结束，分段为 MPEG-TS 或带单一初始化段的 fMP4。不涉及接口注入、隐藏源或凭据复用。

## 发现

长按命中元素、页面内可见的 `<video>`、或页面为播放器发布的定义（`flashvars_<id>.mediaDefinitions`，`format` 为 `hls`/`mp4`，仅 https，`mp4` 需以 `.mp4` 结尾）合并去重后进入「保存视频 · 选择清晰度」。浏览页工具栏的「保存视频」按钮走同一逻辑，不依赖长按位置。`height`/`quality` 决定菜单里的档位标签，正在播放的档位标「正在播放」。

## 下载

原生 `HttpsURLConnection`：逐跳校验 HTTPS 跳转（每个资源最多 4 次），Referer 只带页面 origin，同源请求在完全伪装档下带完整页面地址（部分 CDN 只向带 Referer 的播放器请求供片）。每段按 188/192/204 字节同步字节校验，错误页和截断包直接失败；总时长 1 小时（按播放节奏取片的档位为视频时长加 15 分钟），总体积默认不限，可在设置中调整，单段 32 MiB。清单解析保持"未知即拒绝"：任何 `#EXT-X-KEY`、直播或滑动窗口、`#EXT-X-DISCONTINUITY`、字节范围、独立音轨渲染组都不支持。

请求头的集合与顺序、连接是否复用、TLS 协议与套件顺序、请求之间的调度延迟、分段之间的取片节奏以及是否携带 Cookie，由设置中的「HLS 请求特征」档位决定。默认的「完全伪装」以安卓 Chrome 身份请求并携带 WebView 会话中与请求 URL 匹配的 Cookie；「应用标识」档发送 `VideoPocket-Android-HLS` 并全速下载，不带 Cookie。各档位用于验证服务端对客户端的识别，见 [hls-client-profile.md](hls-client-profile.md)。响应支持 gzip 与 deflate（不声明 br、zstd，因为客户端无法解码），按请求方的 Range 接受从 0 开始的 206。

选定画质后仍可解析下一级主清单，累计最多 5 层。相对路径以跳转后的最终清单地址为准。支持 gzip 清单、UTF-8 BOM 和时间戳、码率等展示标签。短暂网络故障或 HTTP 408、502、503、504 最多重试一次，已开始写入的分段不重放。401、403、429 直接返回错误。

## 封装

TS 分段拼接后用 `MediaExtractor` + `MediaMuxer` 无损封装为 MP4，不重新编码；minSdk 29 起平台封装器支持 B 帧。任何一步失败都回退为 `.ts` 文件（播放器按内容识别），并提示「TS 封装」。fMP4 分段直接拼接。

AAC 的处理是单独的：TS 提取器把一个 PES 内的全部 ADTS 帧**连头**合成一个 access unit 交给封装器（AOSP `ESQueue.cpp::dequeueAccessUnitAAC`），而 `MPEG4Writer` 对 AAC 不做任何剥头（AVC 有 Annex-B 转换，AAC 没有）。原样写入会得到 `esds` 声明裸 AAC、样本却是多帧带 ADTS 头的音轨，Android 解码器读成静音。`Adts` 解析每个 access unit 的 ADTS 头，`TsRemux` 按每帧 1024 个采样拆成独立样本并推算时间戳，输出结构与 ffmpeg `-c copy` 的结果一致（同一 720p 样片 1104 帧 vs 1104 帧）。

## 验证

`tools/dev-check.sh` 跑全部单元与 fixture 测试；`tools/dev-apk.sh` 产出调试签名的 QA 包；真机验收见 `tests/manual-qa.md`。

## 已知风险

- 部分 CDN 按 TLS 指纹拒绝非浏览器客户端的握手（本机 Windows OpenJDK 直连被对端断开，经代理正常）。Android 使用 Conscrypt，指纹不同，需真机确认；Chrome 档位只调整协议版本与密码套件顺序，扩展列表与顺序仍是 Conscrypt 的，JA3/JA4 不会与真实 Chrome 一致。若真机出现握手失败，再评估由页面脚本代取分段的方案。
- `MediaMuxer` 对含 B 帧的样本依赖 Android 10+ 的实现；失败时保留 `.ts`。
- `mp4` 定义若指向返回 JSON 的解析接口而非以 `.mp4` 结尾的文件，当前不列出（本地区该接口返回空数组，无法验证）。
