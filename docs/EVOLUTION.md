# 这个项目是怎么一步步做出来的（演进史）

> 记下来给后来的人看：这条路上「Web 版」不是黑历史，它是整个研究能成功的关键工具。

## 阶段 0 — 调研与可行性

先看别人做了啥：`libfuji` / `furble` / `fujikit` / `fujifilm-ptp-reference` 证明
富士相机的 BLE 触发、WiFi PTP/IP、相册、参数控制都能做。但当时没有现成的
「Android 独立 app + 大模型看画面自动调参」这套整合。

## 阶段 1 — PC 端 Python + 浏览器（`legacy/pc-web/`）

最早的控制台跑在电脑上（WSL 里 Python）：

- `fuji_wifi2.py` — PTP/IP 协议核心（握手、帧、事件）
- `fuji_live_server.py` — 实时取景 + 参数 + AI 调参，`http://127.0.0.1:8091`（MJPEG 流）
- `fuji_album_server.py` — 相册（列表 / 缩略图 / 下载）
- `fuji_server.py` — 统一入口 `:8090`

**为什么先走 Web：**

1. **改一行、刷新浏览器就见效** —— 不用编译、安装 APK，调协议参数（比如 init 包里的客户端名）
   的时候迭代速度是后来 Android 版的几十倍。
2. 电脑上抓包、看日志、跑 exiftool、开 devtools 都方便。
3. 界面用 HTML/JS 写，不用碰 Android 那一套，**先把协议跑通再说**。

**痛点：** 每次都得电脑 + 手机连电脑（adb），切 WiFi 还要靠 `netsh wlan connect`；
出门带着相机就废了 —— 所以才有下一步。

## 阶段 2 — 把服务器塞进手机：WebView 壳 app

把同一套 HTTP 服务（端口 8090）和 HTML 页面塞进 Android app，用 WebView 显示。
这样**脱离了电脑**：手机自己 BLE 触发 → 连热点 → PTP → 显示取景。

这一步把协议从 Python 翻成了 Java，也踩了关键坑：
PTP init 的客户端名必须等于 BLE 写入的 IDEN 名、WiFi 热点是 WPA2-PSK、
`WifiNetworkSpecifier` 需要网络权限……WebView 版验证通了整套链路。

WebView 版的遗憾：`getUserMedia` 的画面被 Chrome 裁窄、切到系统相机就掉热点、
以及用户一句话点醒：「我们做的是 app，为什么要走 webview？」

## 阶段 3 — 原生 UI（现在）

- 原生 Android 控件（连接 / 实时取景 / 参数 / 基准 / AI / 相册 / 进阶区）
- 手机取景改为**系统相机**（相机连接不再断：`WifiNetworkSuggestion` + 前台服务）
- 状态栏显示步骤与耗时、基准重设、胶片模拟 / 白平衡选择、AI 设置、定位环境
- 从相机原片 EXIF 解析画质设置（`FujiExif.java`）
- WebView 版退居 `app/assets/`、PC 版放进 `legacy/pc-web/` 留档

## 结论

- **Web 是研究工具，app 是产品**；先把协议在 Web 上跑通，再原生化，是对的路。
- 现在要补的（USB 写 C1–C7 等）同样可以走「先在 PC/Python 上啃协议 → 再翻 Java」的老路。
