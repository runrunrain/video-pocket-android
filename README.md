# 视频口袋 · VideoPocket

Android 10+ 的轻量网站浏览和视频离线播放器。界面借鉴 macOS 的留白、分组、层次和克制用色，在手机上用底部切换栏连接「浏览」「片库」「设置」。项目不附带任何第三方网站内容。

## 使用

- **浏览**：输入 HTTPS 网址。可后退、前进、重载、切换已知广告域名过滤；加载状态和拦截计数会显示在浏览页。它不保证拦截第一方或剪进视频的广告，站外跳转、弹窗和第三方 Cookie 受限。
- **网页长按保存**：在页面内长按视频画面、可识别的直链或公开下载链接。若页面提供可直接保存的 HTTPS MP4/WebM，可选网页暴露的原文件或备选来源，再指定分类；不会重新编码。只有分段流、跨域内嵌播放器或受保护来源时，不试图提取。不会传递网页的登录 Cookie。已有明确下载按钮的页面也可直接使用。
- **收藏**：浏览时用右上角星标收藏当前地址。「收藏」可打开、改名或移除；收藏留在设备内。
- **片库**：自定义分类支持新建、改名、筛选和删除；删除分类只把视频移到「未分类」，不会删除文件。视频支持播放、改名、换分类和删除。保存 360p、720p 或 1080p 内置测试样片，并断网播放；也可以添加有权保存的公开 HTTPS MP4/WebM 直链。真实画质由网站提供的文件决定，不自动抓取播放地址、不绕过登录、付费、年龄或 DRM 限制。文件存在应用自己的本地目录，卸载会删除。
- **设置与更新**：打开应用时最多每 24 小时检查一次，也能手动检查。发现新版本时先征求确认再下载，随后 Android 系统界面确认安装；应用不会静默安装。网络失败不阻止浏览或本地播放。
- **从 0.1.0 迁移**：0.1.0 是用临时密钥签名的内部原型。从首个公开版 0.2.1 起使用独立应用 ID 和长期发布签名，因此会并排安装，不会覆盖旧版、迁移旧下载或要求先卸载。

## 公共分发源

[GitHub Releases](https://github.com/runrunrain/video-pocket-android/releases/latest) 是唯一内置更新源。建议首次安装从该页下载稳定版本 APK。更新器检查版本号、APK 大小与 SHA-256、应用 ID，并核对已安装应用的签名证书；仅接受同证书且 Android 版本号更高的 APK。GitHub 上的校验值用于发现传输或打包错误，不替代 Android 签名校验。

## 开发与发布

在 Android Studio 打开本目录，使用 JDK 17、Android SDK 35 和 Gradle 8.9，或运行 `gradle :app:assembleDebug`。调试签名包只适合内部开发，不能覆盖发布签名包。

发布构建以 `release.properties` 为准；提交后推送与版本名相符的稳定标签，例如 `v0.3.0`。GitHub Actions 编译、执行规则测试、验证签名，再发布同一份 APK 和它的 `update.json`。签名材料仅用专用仓库 Secrets 传入，不能提交到公开仓库。每次升级都应增加 `versionCode`；不要修改或重传已经发布的同版本 APK。签名密钥遗失将使已安装的发布版无法原位升级。

也可用 SDK Build Tools 35.0.0、JDK 和 Node.js 18+ 在本机构建：
```sh
export ANDROID_JAR="$ANDROID_HOME/platforms/android-35/android.jar"
export BUILD_TOOLS="$ANDROID_HOME/build-tools/35.0.0"
export KEYSTORE=/private/path/to/release.p12
# 将 KEYSTORE_PASSWORD 从可信的私有凭据存储注入环境。
tools/build.sh
```
内置样片由 `tools/make-samples.sh` 生成。更新元数据由 `tools/release_metadata.py` 从已签名 APK 生成。
