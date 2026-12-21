# 视频口袋 · VideoPocket

Android 10+ 应用，公司网站的安卓客户端之一。核心用途：把只提供在线观看的视频站点上的视频保存为本地文件，断网后仍能在应用内播放。除内置的三段测试样片外，不附带任何第三方内容，也不内置任何站点。

## 功能

### 浏览

- 地址栏只接受 HTTPS。后退、前进、重载；顶层跳转限制在当前站点内，站外跳转和弹窗不自动打开，地址栏可主动打开。
- 可开关的已知广告域名拦截，计数显示在浏览页。它不拦截第一方广告，也不处理剪进视频里的广告。
- 浏览历史保留最近访问的 200 个不同网址，可单条移除或清空；星标收藏最多 150 个网址，可改名。两者只保存在本机。

### 保存视频

浏览页工具栏的「保存视频」按钮或长按播放器，列出页面为自身播放器公开的全部来源：`<video>` 的地址与 `<source>`、可识别的 MP4/WebM 直链、页面发布的播放定义（如 `flashvars_<id>.mediaDefinitions`），以及网页声明的第一方离线接口。同一地址去重；正在播放的档位会标出。

选择档位后确认框显示来源、时长和按码率估算的体积，再选分类开始。保存期间片库显示进度，可取消；取消或失败不留下半成品。文件以页面标题命名，可改名、移动分类、删除。

| 来源 | 处理方式 | 条件 |
|---|---|---|
| HTTPS MP4/WebM 直链 | 系统 DownloadManager 后台下载，带页面 origin 作 Referer | 网页公开暴露的地址 |
| 无加密 HLS 点播，MPEG-TS 分段 | 原生下载全部分段，校验 188/192/204 字节同步后拼接，再用 `MediaExtractor` + `MediaMuxer` 无损封装为 MP4；封装失败时保留 `.ts` | 完整 VOD（`#EXT-X-ENDLIST`），分段可来自页面公开的 CDN |
| 无加密 HLS 点播，fMP4 分段 | 校验 box 结构后直接拼接 | 单一初始化段，音视频同流 |
| 站点授权离线接口 | 用网页登录态向同源接口申请短时许可，原生兑换文件 | 站点按 [docs/first-party-offline.md](docs/first-party-offline.md) 接入 |

设置中的「缓存大小」适用于 HLS 和站点授权视频，默认不限单个视频总大小，也可选 512 MiB、1、2、4 或 8 GiB。调整只影响新加入的任务。系统直链下载不受该选项影响。HLS 仍有下载时限（全速 1 小时；按播放节奏取片的档位为视频时长加 15 分钟）和 32 MiB 单段上限，转封装时需要额外存储空间。

设置中的「HLS 请求特征」决定清单与分段请求向服务器呈现的形态。默认是「完全伪装」：以安卓 Chrome（hls.js）身份发出完整的浏览器请求头，UA 平台、客户端提示与设备 TLS 栈一致；复用连接，跳转与重试的响应体读尽后归还；同源请求携带完整页面地址作 Referer；清单跳转、首段与缓冲填充之间有随机调度延迟；先填 30 秒缓冲再按播放速度取片；并像浏览器一样为每个请求 URL 携带当前网页会话中匹配的 Cookie。另可选应用标识（`VideoPocket-Android-HLS`，全速，不带 Cookie）、ExoPlayer、Chrome 桌面/安卓与 Safari iOS（含两字节 Range 探测）。各档位都不改变可保存的来源范围，用于验证服务端对客户端流量的识别与防御，各档位的服务端可见特征与检测建议见 [docs/hls-client-profile.md](docs/hls-client-profile.md)。

**不支持**：任何加密清单（`#EXT-X-KEY`）、直播或滑动窗口、`#EXT-X-DISCONTINUITY`、字节范围、独立音轨或字幕渲染组、只提供 `blob:` 地址的播放器、受 EME 保护的播放器，以及需要登录、付费、年龄验证或 DRM 的来源。HLS 逐跳校验 HTTPS 重定向，站点授权下载仍不跟随重定向。只有「完全伪装」档位会读取 WebView 会话中与请求 URL 匹配的 Cookie 并发给对应主机，与浏览器自己的行为相同；其它档位不读取也不发送 Cookie。

### 片库

- 片库的下载队列统一安排 HLS、站点授权文件和直链。默认同时下载 5 个，可在设置中选择 1 至 10 个。调低上限时，已有任务继续，剩余任务按加入顺序补位。系统可能进一步限制直链下载。
- 下载队列显示各任务的实际接收速率。应用内下载按 HTTP 响应体字节统计，系统直链按 DownloadManager 报告的字节增量统计。分段间等待、断网时可能显示 0 B/s。
- 应用内下载通过数据同步前台服务在后台运行。HLS 把待下载清单（可能含签名 URL）、分段进度和临时视频放在应用私有的非备份目录。网络中断后自动重试，进程被回收后在服务重启或重新打开应用时恢复。只重下未完成的分段。取消任务、成功保存或最终失败后清理记录。
- 已交给 Android 的直链由系统管理。站点授权文件在服务器支持 Range 且提供强 ETag 时从断点续传，否则重新请求完整文件。一次性授权和等待提交给系统的直链仅在内存中保留，进程结束或授权到期后可能需要重新申请。
- 点收藏卡片直接打开网页，点右侧「⋯」管理收藏。保存视频时可按格式、画质和来源域名选择。
- 自定义分类：新建、改名、筛选、删除；删除分类只把视频移到未分类，不删文件。
- 片库播放支持普通和全屏手势。轻点播放或暂停，横滑按距离预览并在松手时跳转，滑满一屏最多跳转 120 秒。左半屏上下滑调整当前窗口亮度，右半屏调整系统媒体音量。文件保存在应用私有目录，卸载即删除。
- 内置 360p/720p/1080p 三段测试样片，可离线保存用于验证播放链路；也可手动输入有权保存的公开 HTTPS MP4/WebM 直链或 `.m3u8`。

### 更新

应用内更新以 [GitHub Releases](https://github.com/runrunrain/video-pocket-android/releases/latest) 的最新稳定版为唯一来源，启动时最多每 24 小时检查一次，也可手动检查。发现新版本先确认再下载，校验版本号、应用 ID、大小、SHA-256 和签名证书与已安装应用一致后，交由 Android 系统界面确认安装。网络失败不影响浏览和本地播放。

## 代码结构

单个 Gradle 模块 `app`，包名 `com.dot.videopocket`，纯 Java 8 源码，不依赖任何第三方库或 AndroidX，发布包直接用 `javac` + `d8` + `aapt2` 构建。

| 类 | 职责 |
|---|---|
| `MainActivity` | 全部界面：浏览、历史、片库、设置、播放；保存任务的调度与状态 |
| `BrowserActions` / `BrowserActionPolicy` | 长按与页面级发现脚本、来源与书签的信任规则；脚本由 `BrowserActionsTest` 输出后在 Node 里跑夹具 |
| `ClearHls` | RFC 8216 子集解析器：master 变体与 media 清单，未知标签或属性即拒绝 |
| `HlsCache` | 原生 HTTPS 下载：清单与分段，Referer、同步校验、预算与时限 |
| `HlsProfile` | HLS 请求特征档位：请求头集合与顺序、连接复用、TLS 套件顺序、调度延迟、取片节奏、Cookie 携带 |
| `TsRemux` / `Adts` | TS → MP4 无损封装；AAC 按 ADTS 头拆成单帧样本 |
| `AuthorizedFile` / `OfflineAuthorization` / `OfflinePageProtocol` | 第一方授权离线的页面握手与文件兑换 |
| `Policy` | HTTPS 地址、站点范围、广告域名、直链判定 |
| `VideoCatalog` / `BrowserHistory` | 片库元数据、浏览历史（`SharedPreferences`） |
| `AppUpdater` / `UpdatePolicy` / `UpdateFileProvider` | 更新检查、校验与安装 |

## 开发

需要 JDK 17+、Android SDK Platform 35 与 Build-Tools 35.0.0、Node.js 18+。可用 Android Studio 打开，或：

```sh
export JAVA_HOME=/path/to/jdk
export ANDROID_HOME=/path/to/android-sdk
tools/dev-check.sh   # 编译生产代码与全部测试，运行所有单元和夹具测试
tools/dev-apk.sh     # 用本机调试密钥签名的 QA 包，输出到 build/qa/，仅供内部测试
```

`dev-check.sh` 和 `dev-apk.sh` 在 WSL 下可直接使用 Windows 侧的 JDK 和 SDK（`JAVA_HOME` 指向 `/mnt/c/...` 即可）。

测试在 `tests/`：Java 单元测试直接以 `android.jar` 为引导类路径运行，不启动模拟器；浏览器行为由 `BrowserActionsTest --emit-script` 输出真实脚本后交给 Node 夹具（`browser-gesture.test.js`、`page-player-fixture.test.js`、`offline-grant.test.js`）；`first-party-fixture.test.js` 启动本地 HTTP 服务验证授权握手。真机验收步骤见 [tests/manual-qa.md](tests/manual-qa.md)。

## 发布

版本以 `release.properties` 为准。每次发布同时递增 `versionCode` 和 `versionName`，提交后推送与版本名一致的稳定标签（如 `v0.3.1`）。GitHub Actions 会校验标签与版本一致，编译并执行全部测试，用仓库 Secrets 中的发布密钥签名，核对签名证书摘要，再把同一份 APK 与 `update.json` 发布为 GitHub Release。

签名材料只存在于仓库 Secrets，不进入代码；已发布的版本不得修改或重传同版本 APK；调试签名的 QA 包不能作为发布件。签名密钥遗失会使已安装的发布版无法原位升级。发布验收见 [tests/release_qa.md](tests/release_qa.md)。

## 已知限制

- 部分站点向播放器公开的 MP4 定义指向返回 JSON 的解析接口而非以 `.mp4` 结尾的文件，当前不列出，这类站点只能走 HLS。
- 分段封装依赖 Android 10 起平台封装器对 B 帧的支持；个别设备若封装失败会得到 `.ts` 文件。
- 部分 CDN 按 TLS 指纹拒绝非浏览器客户端的握手，真机验收时需确认目标站可用，详见 [docs/hls-ts-remux.md](docs/hls-ts-remux.md)。
- 完全伪装档位只模拟请求头、连接复用、调度延迟、节奏与 Cookie；TLS 扩展顺序、HTTP/2 帧参数、br/zstd 解码与页面心跳仍是本应用的形态，服务端跨层比对可以识别，见 [docs/hls-client-profile.md](docs/hls-client-profile.md)。
