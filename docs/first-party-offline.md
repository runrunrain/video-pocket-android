# 第一方网页的离线保存接口

此接口由你们控制的网页和媒体服务显式接入。播放器无需显示下载按钮。不要在第三方网页注入接口、复用第三方凭据、抓取隐藏源或绕过保护。

## 网页声明

在顶层页面的 `<video>` 元素设置 `data-offline-endpoint`，例如：

```html
<video src="/watch-media/demo.mp4" controls data-offline-endpoint="/api/videos/demo/offline"></video>
```

页面、接口和最终文件必须使用同一 HTTPS 来源（协议、主机、端口），支持相对地址。接入后用户在应用内选择保存，客户端不自动探测未声明的接口。

## 签发离线下载许可

WebView 发起 `POST /api/videos/demo/offline`，不提交请求体；使用网页现有同源登录会话，请求 `Accept: application/json`，拒绝重定向。服务端应保留现有 CSRF 防护，要求同源 `Origin`，并在存在 Fetch Metadata 时拒绝跨站请求；不要添加宽松 CORS 白名单。

服务端从会话确定用户，按 URL 中的视频 ID 验证该用户是否可离线保存。如果产品规则是「有权观看即有权离线」，也应明确由服务端执行。未登录返回 `401`，已登录但无权限返回 `403`，不要重定向到登录页。成功返回 `200`、`Content-Type: application/json` 和 `Cache-Control: no-store`。

```json
{"url":"/offline/videos/demo?grant=OPAQUE_TOKEN","mime":"video/mp4","bytes":417783,"title":"示例视频"}
```

`url` 只能是同源的 HTTPS 文件地址，支持相对路径；`mime` 是 `video/mp4` 或 `video/webm`；`bytes` 是原文件准确字节数的正整数；`title` 可选。不要返回 HLS 清单、播放页，也不要返回 WebView 会话或长期凭据。

## 兑换许可与写入文件

原生客户端下载 `url`，不转发 WebView Cookie，不跟随重定向。服务端发放不可预测、短时、单次的凭据，将它绑定到用户和具体文件，并原子化校验和消费。文件端点不依赖 Cookie，对正确凭据直接返回 `200`、准确的 `Content-Type`、`Content-Length` 和文件字节；过期、撤权、路径不符或重放应拒绝。避免在访问日志、分析平台或跳转目标记录完整凭据。失败后如需重试，应重新签发，不复用旧凭据。

文件保存在客户端的应用私有目录。签发后是否允许永久离线、登出是否应移除、是否需要离线到期都属于另行明确的产品规则；仅靠签发短时地址不能在断网时撤回已保存文件。

## 本地参考测试

在仓库目录运行 `node tests/first-party-fixture.test.js`。它只启动绑定到 `127.0.0.1` 的临时 HTTP 服务，用仓库内自制样片验证登录拒绝、授权拒绝、跨站拒绝、文件字节、单次许可、过期以及撤权。该测试不是生产后端，也不把 HTTP 计入安卓正式接口支持范围。Android WebView 加载、真实后端接入和真机断网播放需另外验收。
