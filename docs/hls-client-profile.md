# HLS 客户端特征档位：服务端识别验证

用途：用本应用的 HLS 传输层作为可控的"客户端样本发生器"，逐档位验证服务器对非播放器下载流量的识别与防御。只对已授权的自有服务使用。

边界：档位只改变清单与分段请求的形态（请求头、连接复用、TLS 配置、调度延迟、取片节奏，以及是否携带网页会话的 Cookie）。所有档位都不改变可保存的来源范围，不绕过任何清单校验，也不解密任何内容。默认档位是「完全伪装」；「应用标识」与旧版请求逐字节一致。

## 档位

设置 → 「HLS 请求特征」。只影响新加入的任务。

| 档位 | 身份 | 请求头 | 连接 | TLS | 调度与节奏 | Cookie |
|---|---|---|---|---|---|---|
| **完全伪装（默认）** | Chrome 124 / Android 14（hls.js） | 完整浏览器头；同源请求带完整页面 Referer | 复用，跳转与重试响应读尽后归还 | Chrome 协议与套件顺序 | 清单跳 20–80 ms、首段前 60–240 ms、缓冲填充 5–30 ms；先填 30 s 缓冲再按播放速度 ±10% | 按请求 URL 现算网页会话 Cookie |
| 应用标识 | `VideoPocket-Android-HLS` | UA、Referer(origin)、`Accept-Encoding: gzip`（清单）/`identity`（分段） | 每个请求后断开 | 平台默认 | 全速突发 | 无 |
| ExoPlayer 播放器 | `ExoPlayerLib/2.19.1 (Linux;Android 14) …` | UA、Referer、`Accept-Encoding: gzip` | 复用 | 平台默认 | 先填 50 s 缓冲，再按播放速度 | 无 |
| Chrome 桌面版（hls.js） | Chrome 124 / Windows 10 | 完整浏览器头 | 复用 | Chrome 协议与套件顺序 | 先填 30 s 缓冲，再按播放速度 | 无 |
| Chrome 安卓版（hls.js） | Chrome 124 / Android 14 | 同上，`sec-ch-ua-mobile: ?1` | 复用 | 同上 | 同上 | 无 |
| Safari iOS（原生 HLS） | iOS 17.4 Safari | `Range`、`Sec-Fetch-Dest: video`、`Sec-Fetch-Mode: no-cors`，无 Origin | 复用 | 平台默认（Apple 栈与 Chrome 不同，套用 Chrome 列表反而更远） | 先填 20 s 缓冲，再按播放速度 | 无 |

为什么默认身份是安卓 Chrome：设备本身是 Android，TLS 栈是 Conscrypt。只有这个身份能让 UA 平台、`sec-ch-ua-platform: "Android"` 与 TLS 栈三者一致；桌面 Windows 或 iOS 身份在跨层比对下自相矛盾。

浏览器档位的请求头与顺序（HTTP/1.1 可见；HTTP/2 下 HPACK 之后顺序信号变弱）：

```
Range: bytes=0-            仅 Safari 档的媒体资源；首个媒体资源先发 bytes=0-1 探测
User-Agent: …
Accept: */*
Accept-Language: …
Sec-Fetch-Site: same-origin | same-site | cross-site
Sec-Fetch-Mode: cors | no-cors
Sec-Fetch-Dest: empty | video
Referer: https://<页面主机>/      跨源为 origin，等价于 Referrer-Policy: strict-origin-when-cross-origin
Referer: https://<页面主机>/<路径>?<查询>   仅完全伪装档的同源请求，去掉 #片段
Accept-Encoding: gzip, deflate
Origin: https://<页面主机>         仅 hls.js 档位且非 same-origin
Cookie: …                       仅完全伪装档，按请求 URL 取网页会话中的匹配项
sec-ch-ua / sec-ch-ua-mobile / sec-ch-ua-platform    仅 Chrome 档位
```

节奏模型：先连续取 N 段填满缓冲（N = 缓冲秒数 ÷ 平均分段时长），之后每"播放完"一段取下一段，间隔 = 刚播完那段的 `EXTINF` × (1 ± 10%)。按播放节奏取片时，缓存耗时接近视频时长，下载时限相应改为「视频时长 + 15 分钟」与 1 小时取大。

## 服务端可见特征与检测建议

按层列出服务端能看到的信号、各档位的表现和可落地的检测方式。前四层任何一条都能在访问日志或 TLS 日志里直接核对。

### 1. 应用层请求头

| 信号 | 应用标识 / ExoPlayer | Chrome / Safari 档 | 完全伪装 | 检测建议 |
|---|---|---|---|---|
| User-Agent | 自报应用或媒体库名称，单条规则即命中 | 与真实客户端字符串一致 | 一致，且平台与设备一致 | 维护已知工具 UA 规则；对浏览器 UA 必须配合下文的跨层一致性校验 |
| 头集合完整性 | 缺 `Accept`、`Accept-Language`、`Sec-Fetch-*` | 齐全 | 齐全 | 浏览器 UA 但缺 `Sec-Fetch-*` 或 `Accept-Language` 即判伪 |
| `Accept-Encoding` | 分段请求 `identity`，浏览器从不这样发 | `gzip, deflate`，**缺 `br, zstd`** | 同左 | 真实 Chrome 57+ / Safari 11+ 必带 `br`；浏览器 UA 却无 `br` 为高置信信号 |
| `Sec-Fetch-Site` 与 Host/Referer 一致性 | 不发送 | 按主机计算：同主机 same-origin、末两段相同 same-site、否则 cross-site | 同左 | 用 PSL 计算注册域比对；对 `co.uk` 类域名本工具会算错，暴露不一致 |
| `Origin` | 不发送 | hls.js 档跨源时带、Safari 档不带 | 同 hls.js 档 | 与 `Sec-Fetch-Mode` 组合校验：`cors` 无 Origin 或 `no-cors` 带 Origin 即异常 |
| `Referer` 长度 | origin | 同源请求也只发 origin | 同源请求发完整页面 URL（去掉片段） | 与页面响应的 `Referrer-Policy` 比对：页面声明 `origin`/`no-referrer` 时出现完整 URL 即异常 |
| `Cookie` | 无 | 无 | 按请求 URL 取 WebView 会话的匹配 Cookie，跳转后按新 URL 重算 | 核对 Cookie 与同一会话网页请求的一致性；有分片请求却无任何 Cookie 需结合其它信号；Cookie 的 `Secure`/`Domain` 匹配由 WebView 的 CookieManager 决定 |
| `sec-ch-ua` 与 UA 版本 | 无 | 固定 Chrome 124，GREASE 品牌串为 `Not-A.Brand`;v="99" | 同左 | 核对品牌串格式与版本的关系（Chrome 每个版本的 GREASE 形态固定） |

### 2. 传输层

| 信号 | 应用标识 / ExoPlayer | Chrome / Safari 档 | 完全伪装 | 检测建议 |
|---|---|---|---|---|
| 连接复用 | 应用标识档每个分段一次 TCP + TLS 握手 | 复用同一连接 | 复用；跳转与 502/503/504 重试的响应体读尽后归还连接 | 按「握手次数 ÷ 分段数」判别；接近 1 即非播放器 |
| TLS 指纹（JA3/JA4） | Conscrypt 默认 | Chrome 档只改了协议版本与密码套件顺序；扩展列表与顺序、supported_groups、signature_algorithms、ALPN 仍是 Conscrypt 的 | 同左，但与 Android UA 平台一致 | 直接比对 JA3/JA4；Windows/iOS 档位的 UA 与 TLS 栈矛盾可单条定性，完全伪装档仍需与真实 Chrome Android 的 ClientHello 比对 |
| HTTP 版本与 h2 指纹 | 取决于 CDN 是否提供 h2 | 同左 | 同左 | Android 内置 OkHttp 的 SETTINGS 帧参数与 Chrome 不同，可作 h2 指纹 |

### 3. 行为层

| 信号 | 应用标识 | 缓冲档位 | 完全伪装 | 检测建议 |
|---|---|---|---|---|
| 取片节奏 | 以带宽极限连续请求，间隔由网络决定 | 填满缓冲后间隔 ≈ 分段时长 ± 10%，抖动为均匀分布 | 同左 | 统计相邻分段请求间隔的均值与分布形状；真实播放器的间隔受缓冲策略和网络影响，不是均匀分布 |
| 思考时间 | 无：清单返回后立刻请求下级清单与首段 | 无 | 清单跳 20–80 ms、首段前 60–240 ms、缓冲填充 5–30 ms，均为均匀分布 | 真实播放器的延迟来自解析、首帧与网络，分布形状不同且方差更大；固定区间内的均匀分布可被足够样本识别 |
| 请求序列 | master → 选中档 → 分段 | Safari 档首个媒体资源先 `Range: bytes=0-1`（206，2 字节）再 `bytes=0-` | 同 hls.js | Safari UA 却无两字节探测即判伪；探测响应非 206 本工具直接失败 |
| 分段范围 | 顺序请求全部分段 | 同左 | 同左 | VOD 完整顺序拉取本身不是异常，需与 Cookie、心跳等上下文结合 |

### 4. 会话上下文（本工具不模拟的部分）

- **页面行为缺失**：真实网页播放器会触发页面脚本的心跳、统计信标与播放进度上报；只有分片请求而没有这些请求是强信号，即便 Cookie 齐全。
- **蜜罐档位**：在主清单放一个真实播放器不会选择的档位（例如声明不支持的 CODECS）。本工具只请求用户选中的一档，但会先 GET master；枚举全部档位的工具会直接暴露。
- **Cookie 范围**：完全伪装档只携带 WebView 会话中与请求 URL 匹配的 Cookie；不会产生新的会话、不会刷新令牌，也不会触发页面脚本设置的 `__cf_bm` 等由脚本续期的 Cookie 续期。
- **跨层一致性**：UA 平台、TLS 栈、`sec-ch-ua-platform`、`Accept-Language` 与 IP 地理位置之间的矛盾是最可靠的判据；任何单层伪装都应被另一层校验。

## 验证步骤

1. `tools/dev-apk.sh` 产出 QA 包并安装；准备一个可控的 HTTPS HLS 点播（可用内置样片，或在自有服务上部署双档位点播）。
2. 服务端开启采集：完整请求头与顺序（反向代理需记录原始头）、TLS 握手指纹、连接 ID、毫秒级时间戳、Cookie 与会话 ID。
3. 依次切换六个档位，对同一清单各保存一次，记录每个档位的请求序列。完全伪装档先在 WebView 中打开过页面，使会话 Cookie 存在。
4. 对照上表逐条核对：规则命中记为通过；未命中记入缺口，区分「本工具尚未模拟的真实客户端特征」与「服务端规则缺失」。
5. 单元测试覆盖请求头集合与顺序、连接复用与跳转读尽、deflate 清单、Safari 探测与 206 处理、取片节奏与思考时间、按跳重算的 Cookie：`tools/dev-check.sh` 中的 `HlsProfileTest`、`HlsTransportTest`。

## 实现位置

`HlsProfile` 定义档位、请求头顺序、`Sec-Fetch-Site` 计算、思考时间与节奏模型、TLS 套件包装；`HlsCache` 按档位设置请求头、决定是否断开连接、处理 gzip/deflate、Range 与探测、按节奏休眠，并通过注入的 `CookieSource` 为每个请求 URL 取 Cookie（`MainActivity` 注入 WebView 的 `CookieManager`）；`ClearHls.Plan` 携带每段的 `EXTINF` 时长供节奏使用。
