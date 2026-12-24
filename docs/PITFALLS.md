# 避坑指北 / Pitfall Guide

都是这个项目里**真实踩过**的坑，按类别整理。机型：Fujifilm X-T5 / 固件 4.31（除非另注）。

---

## 1. BLE（配对 / 触发）

| 坑 | 现象 | 解法 |
|---|---|---|
| 相机没进「配对注册」 | 系统弹出配对弹窗，点了确认也失败；`bond_state` 回到 0 | 相机：`MENU → 网络/USB 设置 → 蓝牙/智能手机设置 → 配对注册`，两边确认同一个 6 位码 |
| 配对刚完成链路断开 | 读 SEC 返回空 | 重新 `connectGatt` 一次再读 |
| **IDEN 名 ≠ PTP init 客户端名** | PTP 连上后 82 字节 init 被 ACK，但**没有** 68 字节 type-2 init ack，4 秒后被 RST，`no init ack` | BLE 写 IDEN 用的名字必须和 PTP init 包里的客户端名**完全一致**（我们用 `fuji-py`；开源版改成用户可配的 `IDEN_NAME`，两处共用） |
| SEC 固定值 | 读不到 SEC 时配对失败 | 回退写 `0e af 02 20`（第 4 字节改 `0x20`）；能读到就用读到值改第 4 字节 |
| 触发流程顺序 | 不按顺序相机不进 READY | `SHUT 01 00` → `SHUT 00 00` → sleep 1s → `TRIG`：`04 00` = 实时取景，`03 00` = 相册；然后等 IND1 通知 `01`（最多 30s，期间每 8 次轮询读一次 IND1 兜底） |
| 扫描慢 | 连一次要 30s+ | 回调式扫描 + `SCAN_MODE_LOW_LATENCY`；只订阅 4 个特征；`connect_init_fast` 15s 超时；实测 18s |
| 相机卡在等待界面 | BLE 不再广播，怎么连都失败 | 一般是之前 PTP 超时（比如没开镜头盖）。**关机重启相机** |
| 读 SSID/密码 | 不想让用户手填 | 服务 `4e941240-…` 下：SSID 特征 `bf6dc9cf-…`、密码特征 `e809256a-…`；先看通知数据，读不到再 `read`（我们两种都做了） |

## 2. WiFi（热点 / WifiNetworkSpecifier）

| 坑 | 现象 | 解法 |
|---|---|---|
| 按 WPA3 建 specifier | `onUnavailable`，连不上 | X-T5 热点是 **WPA2-PSK** → `setWpa2Passphrase` |
| 缺权限 | 连接直接失败 | `CHANGE_NETWORK_STATE` + `ACCESS_NETWORK_STATE` + `NEARBY_WIFI_DEVICES`（13+）+ 定位权限 |
| OPPO 弹「选择网络」 | 系统弹窗要你点一下那个网络 | 用 adb/uiautomator 点它，或让用户点；我们写了 `/tmp/adb_tap_net.py` 自动点 |
| 热点还没广播 | `onUnavailable` 立刻返回 | `joinRetry`：每 1.5s 重试，最多 60s；BLE 触发后先等 0.6s 再开始 join |
| **切到别的 app 就断网** | 跳系统相机/切后台 → 热点连接被系统释放 | ①`WifiNetworkSuggestion`（用户允许一次，系统把它当已保存网络）②连接期间前台服务 `ConnService`（通知栏「富士相机已连接」）。实测两者一起用后**切系统相机不再断** |
| 相机热点没外网 | 系统可能弹「此 WLAN 无法访问互联网」 | 正常现象，保持连接即可 |
| 相机屏幕变黑 | 连上热点后相机屏幕不显示东西 | 正常：遥控会话相机屏幕黑屏，断开后恢复 |

## 3. PTP/IP 协议

- 端口：`55740` PTP、`55741` 事件、`55742` 视频。
- 遥控初始化顺序：`OpenSession` → `1015 d212` → `1015 df24` → `1016 df00=6` → `1016 df01=22` → 读 `df2a` 写回 → `902b` → `101c [0,0]` → 连 55741/55742。
- **一个会话只能一种模式**：live(`04 00`) / gallery(`03 00`)。切换必须断开重连（30–60s），UI 要弹窗确认。
- 拍照握手：`C004 → C001 → 0x9022 → 400D`，顺序不能乱。
- 实时帧：18 字节头 + JPEG（640×480，约 22KB，25–30fps）。
- 步进：`902C` 快门 / `902D` 光圈 / `902E` 曝光补偿，参数 `1`=上 `0`=下；其它属性 `1016` 直写。

### 3.1 `500e` 不实时刷新（最大的坑）

- 现象：快门拨盘拨到 **A**，读 `d212` 仍是 `500e=1`（M）+ `d240`，没有 `5010` → EC 调不了。
- **解法：让相机按一次快门**，之后才变 `500e=3`（A）、`d240` 消失、`5010` 出现。
- 所以：app 里判断「拨盘在 A」= 等一次快门；或直接提示用户按一下快门。
- `5010`（曝光补偿）只在 A/S/P 模式存在；M 档直写 `1016` 能存但**不生效**。
- `d212` 随拨盘变化：A 档（快门盘）无 `d240` 有 `5010`；M 档有 `d240` 无 `5010`。

### 3.2 常用属性码

| 属性 | 含义 | 备注 |
|---|---|---|
| `5007` | 光圈 | val/100（400=f/4.0，560=f/5.6） |
| `5010` | 曝光补偿 | val/1000 EV（333=+0.33） |
| `d240` | 快门 | M 档才有 |
| `d001` | 胶片模拟 | 1 Provia、20 Reala Ace… |
| `5005` | 白平衡 | 2 Auto、4 Daylight… |
| `d02a` | ISO | `0x80000c80` 等是 Auto 变体 |
| `500e` | 曝光模式 | 1=M、3=A、4=S（不实时刷新！） |
| `d242` | 电量 | |
| `500a` | 对焦模式 | 只读 |

### 3.3 读不到/写不进的画质类参数

颗粒、色彩效果、色彩FX蓝、高光/阴影、色彩、锐度、高ISO降噪、清晰度、动态范围、镜头优化器、色彩空间、白平衡偏移、快门类型、防抖 —— **WiFi 遥控会话下读回 0 字节、写无效**。
只能：从**相机原片的 EXIF（Fuji MakerNote）** 读出来，AI 给手动建议（见第 5 节）。

### 3.4 其它相机行为

- 没开镜头盖 → 取景全黑 + PTP 超时 → 相机卡在等待界面不广播 BLE → 关机重启。
- 相机有自动返回（约 285s）计时，不要指望会话一直活着。
- 连上后不断开：相机一直黑屏在遥控状态，要退出就点「断开」。

## 4. Android 端

| 坑 | 解法 |
|---|---|
| WebView `confirm()` 不显示 | 用 `WebChromeClient.onJsConfirm` 弹原生 `AlertDialog`（WebView 版历史） |
| WebView `getUserMedia` 画面被裁窄 | 流是 `aspectRatio 0.75 / 480×640`，比系统相机视野窄 → 直接弃用 WebView 取景 |
| 在 app 内做 Camera2 预览 | 4:3 拉伸 → `height = width*3/4`；旋转畸变 → `TextureView.setTransform`；最后**改成跳系统相机**更省事（还和微信拍照体验一致） |
| 跳系统相机会断热点 | 见 2. 的 Suggestion + 前台服务 |
| 前台服务 | Android 14 要声明 `foregroundServiceType="connectedDevice"` + `FOREGROUND_SERVICE_CONNECTED_DEVICE`，13+ 还要 `POST_NOTIFICATIONS` 才能看到通知 |
| 版本检查 | 每次发 APK 都递增 `versionCode/versionName` |
| 抓包 | 手机 `su -c /system/bin/tcpdump -i any -n -s0 -w /data/local/tmp/cam.pcap "host 192.168.0.1"` |
| 看焦点 | `adb shell dumpsys window \| grep mCurrentFocus` |
| 调 HTTP 服务 | `adb forward tcp:18090 tcp:8090` |

## 5. EXIF / Fuji MakerNote（进阶区画质设置）

| 坑 | 解法 |
|---|---|
| MakerNote 结构 | 开头 `FUJIFILM`，第 8–12 字节是 LE 的 IFD 偏移（相对 MakerNote 起始）；IFD 项里的偏移也都相对 MakerNote 起始 |
| 值的类型 | 大多是**内联 int32/int16**（值直接在 4 字节里）；但有两类要走偏移：`0x1422`（count=3 的 int16 数组）、`0x100a`（count=2 的 int32 = WB 偏移 R/B） |
| 取值换算 | 饱和 `0x1003` ÷128；`0x1040/0x1041` 高光/阴影 = −val/16；清晰度 `0x100f` ÷1000；WB 偏移 ÷20；NR `0x100e` 是特殊码表 |
| 有些项没有 | 「光滑皮肤」exiftool 的 FujiFilm 表里没有（X-T5 也没找到对应标签）→ 读不到；「D范围优先级」只有设置了才会有 `0x1443-0x1445` |
| 只有原片才有 | 实时取景帧是空的 JPEG —— 没有 EXIF，只能从相机相册下载原片读 |
| 机型差异 | fujikit 的映射在 X100VI 上硬件验证过；X-T5 用的是 helios 的参考映射 → 新机型要自己核对 |

## 6. AI / prompt

- **一定要告诉 AI 图片来源**：实时取景帧 / 相机原图 / **手机照片**（手机照片会经过手机 ISP 处理，不能照搬它的曝光和色彩）。
- 快门盘在 A 时：plan 里 `shutter` 必须留 `null`，要改亮度让 AI 用 `exposure_comp`。
- 调大模型期间**要释放相机锁**（否则超时期间别的操作全卡住）。
- API Key 永远不要写死/进日志（开源版用户自己填，只存 SharedPreferences）。

## 7. 构建（无 Gradle）

- `aapt2 compile/link → javac --release 8 → d8 --min-api 26 → zipalign → apksigner`。
- 用 lambda 就不要加 `-source 8 -target 8`（会报错），用 `--release 8`。
- `MainActivity` 里加了 `onActivityResult` 记得 import `Intent` 等，缺 import 报错很隐晦。
- 签名 keystore 不要进仓库（`.gitignore` 已挡）。

## 8. 开源 / 发布

- **所有个人凭据先扒干净**：热点 SSID、WPA2 密码、BLE IDEN 名、BLE MAC、API Key、日志、抓包 → 改用运行时输入（「连接设置」+ BLE 自动读）。
- 引用了别人的协议文档要写 NOTICE（见 [NOTICE.md](../NOTICE.md)）。
- 本机直连 github.com 可能被墙（TLS 被断）→ 用 `api.github.com` 的 Git Data API 推（建 blob → tree → commit → 改 ref）。
- Token 贴在聊天里 = 已泄露，用完立刻 Revoke。
