# 富士 X-T5 AI 摄影助手（Android 独立 app） / Fujifilm X-T5 AI Photo Assistant (standalone Android app)

**中文** · [English](README.en.md) · [日本語](README.ja.md) · [한국어](README.ko.md) · [繁體中文](README.zh-TW.md)

> **非官方项目**，未获 FUJIFILM 授权或认可。仅支持 Fujifilm X-T5（固件 4.31 上验证）。 / **Unofficial project**, not affiliated with or endorsed by FUJIFILM. Tested only on X-T5 (firmware 4.31).
>
> 一个完全跑在手机上的富士相机遥控 + AI 调参 app：**BLE 触发相机开热点 → WiFi PTP/IP 连接 → 实时取景 / 拍照 / 参数控制 / 相册 / AI 一键调参**。不需要电脑，不需要官方 XApp，不依赖 WebView（原生 Android UI）。
>
> A fully on-phone Fujifilm remote + AI tuning app: **BLE-triggered camera hotspot → WiFi PTP/IP → live view / capture / parameter control / album / one-tap AI parameter tuning**. No PC, no official XApp, no WebView (native Android UI).

## 功能 / Features

- 连接相机（BLE 触发 + WPA2 热点 + PTP/IP），状态栏显示步骤与预计耗时 — Connect camera (BLE trigger + WPA2 hotspot + PTP/IP) with a step/ETA status bar
- 实时取景（640×480 JPEG 流）+ 拍照 — Live view stream + shutter
- 参数控制：快门 / 光圈 / 曝光补偿（`902C/902D/902E` 步进）、ISO、胶片模拟、白平衡 — Shutter / aperture / exposure comp, ISO, film simulation, white balance
- **目标基准**：连接后自动把相机调到固定基准（1/125 · f/5.6 · ISO Auto · EC 0 · WB Auto · Provia），并逐项显示 ✓/✗ — Target baseline preset applied on connect, with per-item ✓/✗
- **AI 一键调参**：取景帧 / 相机原图 / 手机照片发给大模型（OpenAI 兼容接口，自填 Base URL / Key / Model），自动写回相机 — AI tuning via any OpenAI-compatible endpoint (your own key)
- **手机相机拍一张**：跳系统相机拍现场 → 照片发 AI → 给出相机参数 — Shoot with the phone camera, let AI suggest camera settings
- **相机相册**：缩略图列表、下载原图 — Camera album with thumbnails and downloads
- **进阶区**：从相机原片 EXIF（Fuji MakerNote）自动解析画质设置（颗粒、色彩效果、FX蓝、高光/阴影、色彩、锐度、高ISO降噪、清晰度、动态范围、镜头优化器、快门类型、防抖、白平衡偏移、D范围优先级）— advanced section parsing image-quality settings from the JPEG's Fuji MakerNote
- 定位环境：当地天气 / 日出日落 / 太阳高度 — Location-based environment info
- **连接设置可留空**：热点 SSID / 密码会通过 BLE 自动读取 — SSID/password are read from the camera over BLE automatically

## 已知限制 / Known limitations

- 只测过 X-T5 / 固件 4.31 — tested only on X-T5 fw 4.31
- WiFi 遥控会话下画质类参数（颗粒、色彩效果、高光/阴影、色彩、锐度、降噪、清晰度等）读不到也写不进，只能靠 EXIF 读 + AI 给手动建议 — those IQ settings are not readable/writable in the WiFi remote session
- 相机 `500e` 不实时刷新：拨盘拨到 A 档后需按一次快门 — `500e` refreshes only after one shot
- 相机端需先做一次配对注册（`MENU → 网络/USB 设置 → 蓝牙/智能手机设置 → 配对注册`）— one-time pairing registration on the camera
- Android 8.0+（minSdk 26），target 34

## 使用前配置 / Setup

首次使用请点 **「连接设置」**：SSID / 密码可留空（自动从 BLE 读取），BLE 设备名默认 `fujiapp`。
AI 用：点 **「AI 设置」** 填 Base URL / Model / API Key（只存手机本地 SharedPreferences，用 Android Keystore 的 AES-256-GCM 加密；已设 `allowBackup="false"` 不参与系统云备份；建议用 https 的 Base URL，http 仅本地模型可用且 Key 会明文传输）。

## 构建 / Build

```bash
# JDK 17 + Android SDK（build-tools 34 + platform android-34）
export JAVA_HOME=/path/to/jdk-17
export ANDROID_SDK=/path/to/android-sdk
bash build.sh          # → out/fuji-app.apk
```

## 项目结构 / Layout

```
app/src/com/hermes/fujiapp/
  MainActivity.java   原生 UI
  Cam.java            PTP/IP 核心
  Ai.java             LLM 调用 / prompt / baseline / env
  Ble.java            BLE 扫描/配对/GATT（触发、SSID+密码读取）
  Net.java            WifiNetworkSpecifier + WifiNetworkSuggestion + 前台服务保活
  FujiExif.java       富士 MakerNote 画质设置解析
  LocalServer.java    本地 8090 HTTP（旧网页版遗留）
  ConnService.java    前台服务（保持连接）
```

## 致谢 / Credits

见 [NOTICE.md](NOTICE.md)。使用了以下项目的协议文档与逆向成果（独立实现，未复制其源码）：
zgrimz/fujifilm-ptp-reference · maam00/fujikit · petabyt/libfuji (MIT) · gkoh/furble (MIT) · ILFforever/fujifilm-ptp-recipes · KyleOndy/dotfiles (helios) · exiftool (FujiFilm.pm) · vekaev/fuji-recipes · ashlaidlaw/fuji-backup · openfugaku/openfugaku-tools

**开发工具 / Development tools**：本项目主要由 AI 编程助手协助完成 —— **Hermes Agent**（Nous Research）+ **DeepSeek** 模型（主力推理/编码）。

## 许可证 / License

**PolyForm Noncommercial 1.0.0**（见 [LICENSE](LICENSE)）：**禁止任何商业用途**（包括公司内部商用、AI 训练/评估/蒸馏）；个人学习、研究、非商业爱好可用，修改/再分发需保留同一许可。商用请先联系作者取得授权（双授权）。source-available，非 OSI 开源。非官方项目，与 FUJIFILM 无关；使用风险自负。

**商业授权咨询**：[提一个 issue](https://github.com/ai-camera-assistant/fuji-ai-assistant/issues/new?template=commercial-license.md)

## 历史 / History

这个项目是从一个 **PC 端 Web 控制台** 长出来的：PC Python + 浏览器 → WebView 壳 app → 现在的原生 app。
演进过程见 [docs/EVOLUTION.md](docs/EVOLUTION.md)，旧 PC Web 版留档在 [legacy/pc-web/](legacy/pc-web/)。
踩过的坑都记在 [docs/PITFALLS.md](docs/PITFALLS.md)（BLE / WiFi / PTP / EXIF / Android / 构建）。
更大的目标（覆盖所有品牌/机型的 AI 相机助手开放计划）见 [docs/VISION.md](docs/VISION.md)。

## 参与贡献 / Contributing

欢迎一起开发！见 [CONTRIBUTING.md](CONTRIBUTING.md) 和 [ROADMAP.md](ROADMAP.md)。
Contributions welcome — see [CONTRIBUTING.md](CONTRIBUTING.md) and [ROADMAP.md](ROADMAP.md).
